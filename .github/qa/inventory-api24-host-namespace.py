#!/usr/bin/env python3
"""Exact disposable namespace diagnostics. No external socket/guest mutation."""
import ipaddress
import json
import os
import pathlib
import re
import socket
import stat
import struct
import subprocess
import sys
import time
from contextlib import ExitStack

PORTS = (5037, 5562, 5563)
SERIAL = "emulator-5562"
FIXED = {
    "boot": "getprop sys.boot_completed",
    "api": "getprop ro.build.version.sdk",
    "hardware": "getprop ro.hardware",
    "model": "getprop ro.product.model",
    "fingerprint": "getprop ro.build.fingerprint",
    "type": "getprop ro.build.type",
    "name": "getprop ro.product.name",
    "device": "getprop ro.product.device",
    "abi": "getprop ro.product.cpu.abi",
    "wifi": "settings get global wifi_on",
    "mobile": "settings get global mobile_data",
    "connections": "dumpsys connectivity",
    "packages": "pm list packages cn.levanll.inventory",
}

def check(ok):
    if not ok:
        raise ValueError("bounded diagnostic check")

def fds():
    # Only descriptors actually inherited by this executable; the directory
    # enumeration fd may disappear, which is not an inherited descriptor.
    for name in os.listdir("/proc/self/fd"):
        check(name.isdecimal())
        try:
            mode = os.fstat(int(name)).st_mode
        except OSError as e:
            check(e.errno == 9)  # EBADF for enumeration's closed descriptor
            continue
        check(not stat.S_ISSOCK(mode))

def readlink_ns(pid, kind):
    check(re.fullmatch(r"[1-9][0-9]*", str(pid)) is not None)
    check(kind in ("user", "net", "pid"))
    v = os.readlink(f"/proc/{pid}/ns/{kind}")
    check(re.fullmatch(kind + r":\[[1-9][0-9]*\]", v) is not None)
    return v

def ns(host_uid, host_gid, host_user, host_net, host_pid):
    check(os.getuid() == 0 and os.geteuid() == 0)
    check(pathlib.Path("/proc/self/uid_map").read_text().split() == ["0", host_uid, "1"])
    check(pathlib.Path("/proc/self/gid_map").read_text().split() == ["0", host_gid, "1"])
    for kind, host in (("user", host_user), ("net", host_net), ("pid", host_pid)):
        check(readlink_ns(os.getpid(), kind) != host)
        check(readlink_ns(1, kind) == readlink_ns(os.getpid(), kind))
    print("QA_NS_IDENTITY=EXACT_MAPPED_PRIVATE_NAMESPACES")

def identity(pid):
    check(re.fullmatch(r"[1-9][0-9]*", pid) is not None)
    for kind in ("user", "net", "pid"):
        check(readlink_ns(pid, kind) == readlink_ns(os.getpid(), kind))
    raw = pathlib.Path(f"/proc/{pid}/stat").read_text()
    check(raw.startswith(pid + " (") and ")" in raw)
    fields = raw.rsplit(")", 1)[1].split()
    check(len(fields) >= 20 and fields[19].isdecimal() and fields[0] != "Z")
    print(fields[19])

def ip_json(*args):
    p = subprocess.run(["/usr/sbin/ip", "-j", *args], stdout=subprocess.PIPE,
                       stderr=subprocess.PIPE, timeout=4, check=False)
    check(p.returncode == 0 and not p.stderr and 0 < len(p.stdout) <= 65536)
    data = json.loads(p.stdout)
    check(isinstance(data, list))
    return data

def only_lo(require_up):
    links = ip_json("link", "show")
    check(len(links) == 1)
    l = links[0]
    check(l.get("ifname") == "lo" and l.get("link_type") == "loopback")
    flags = l.get("flags")
    check(isinstance(flags, list) and "LOOPBACK" in flags)
    if require_up:
        check("UP" in flags)

def loopback_routes(family):
    routes = ip_json(f"-{family}", "route", "show", "table", "all")
    check(1 <= len(routes) <= 8)
    seen = set()
    for r in routes:
        check(isinstance(r, dict) and r.get("dev") == "lo" and r.get("table") == "local")
        check(r.get("type") in ("local", "broadcast"))
        check(not any(k in r for k in ("gateway", "via", "nexthops", "encap", "nhid", "prefsrc2")))
        dst = r.get("dst")
        check(isinstance(dst, str) and dst != "default")
        net = ipaddress.ip_network(dst, strict=False)
        allowed = ipaddress.ip_network("127.0.0.0/8" if family == 4 else "::1/128")
        check(net.version == family and net.subnet_of(allowed))
        if "prefsrc" in r:
            check(ipaddress.ip_address(r["prefsrc"]) in allowed)
        check(net not in seen)
        seen.add(net)
        # No unknown rule/route mechanism or destination. Standard metadata only.
        check(set(r) <= {"type", "dst", "dev", "table", "protocol", "scope",
                         "prefsrc", "flags", "metric", "pref"})
        check(r.get("protocol", "kernel") == "kernel")
        check(r.get("flags", []) == [])
    check(ipaddress.ip_network("127.0.0.1/32" if family == 4 else "::1/128") in seen)

def rules(family):
    result = ip_json(f"-{family}", "rule", "show")
    observed = []
    for r in result:
        check(set(r) <= {"priority", "src", "dst", "table", "protocol", "flags"})
        check(r.get("src", "all") == "all" and r.get("dst", "all") == "all")
        check(r.get("protocol", "kernel") == "kernel" and r.get("flags", []) == [])
        observed.append((r.get("priority"), r.get("table")))
    original = [(0, "local"), (32766, "main")]
    accepted = [original + [(32767, "default")]] if family == 4 else [original, original + [(32767, "default")]]
    check(observed in accepted)

def topology():
    only_lo(True)
    addr = ip_json("addr", "show")
    check(len(addr) == 1 and addr[0]["ifname"] == "lo")
    infos = addr[0]["addr_info"]
    check(isinstance(infos, list) and len(infos) == 2)
    values = {(x.get("family"), x.get("local"), x.get("prefixlen"), x.get("scope")) for x in infos}
    check(values == {("inet", "127.0.0.1", 8, "host"), ("inet6", "::1", 128, "host")})
    loopback_routes(4)
    loopback_routes(6)
    rules(4)
    rules(6)
    for path in ("/proc/sys/net/ipv4/ip_forward", "/proc/sys/net/ipv6/conf/all/forwarding",
                 "/proc/sys/net/ipv6/conf/lo/forwarding"):
        check(pathlib.Path(path).read_text().strip() == "0")
    print("QA_NS_TOPOLOGY=ONLY_LOOPBACK_IPV4_IPV6_NO_FORWARD")

def tcp_parse(raw, family):
    check(family in (4,6) and isinstance(raw, bytes))
    check(0 < len(raw) <= 65536 and raw.endswith(b"\n"))
    lines = raw.decode("ascii","strict").splitlines()
    header = ["sl","local_address","rem_address" if family == 4 else "remote_address",
              "st","tx_queue","rx_queue","tr","tm->when","retrnsmt","uid","timeout","inode"]
    check(bool(lines) and lines[0].split() == header)
    rows = []
    address = r"[0-9A-F]{8}:[0-9A-F]{4}" if family == 4 else r"[0-9A-F]{32}:[0-9A-F]{4}"
    states = {f"{n:02X}" for n in range(1,13)}
    for line in lines[1:]:
        cols = line.split()
        check(10 <= len(cols) <= 32)
        check(re.fullmatch(r"[0-9]+:",cols[0]))
        local,remote,state = cols[1:4]
        check(re.fullmatch(address,local) and re.fullmatch(address,remote) and state in states)
        check(re.fullmatch(r"[0-9A-F]{8}:[0-9A-F]{8}",cols[4]))
        check(re.fullmatch(r"[0-9A-F]{2}:[0-9A-F]{8}",cols[5]))
        check(re.fullmatch(r"[0-9A-F]{8}",cols[6]))
        check(all(re.fullmatch(r"[0-9]+",x) for x in cols[7:10]))
        check(all(re.fullmatch(r"[0-9A-Fa-f-]+",x) for x in cols[10:]))
        if state == "0A": check(int(cols[9]) > 0)
        rows.append((family,local,remote,state,cols[9]))
    return rows

def tcp_rows():
    rows=[]
    for family,path in ((4,"/proc/net/tcp"),(6,"/proc/net/tcp6")):
        with open(path,"rb") as stream:
            raw=stream.read(65537)
        rows.extend(tcp_parse(raw,family))
    return rows

def exact_listener(rows, initial):
    listeners=[r for r in rows if r[3]=="0A"]
    candidates=[r for r in listeners if int(r[1].split(":")[1],16)==5037]
    check(len(candidates)==1 and candidates[0][:2]==(4,"0100007F:13AD"))
    check(not initial or len(listeners)==1)
    return candidates[0]

def parser_selftest():
    h4=b" sl local_address rem_address st tx_queue rx_queue tr tm->when retrnsmt uid timeout inode\n"
    h6=h4.replace(b"rem_address",b"remote_address")
    listening=b" 0: 0100007F:13AD 00000000:0000 0A 00000000:00000000 00:00000000 00000000 0 0 321 1 00000000 100 0 0 10 0\n"
    wait=b" 1: 0100007F:15BA 0100007F:ABCD 06 00000000:00000000 03:00000001 00000000 0 0 0 3 00000000\n"
    v6=b" 0: 00000000000000000000000001000000:13AE 00000000000000000000000000000000:0000 0A 00000000:00000000 00:00000000 00000000 0 0 456 1 00000000\n"
    check(tcp_parse(h4,4)==[] and tcp_parse(h6,6)==[])
    rows=tcp_parse(h4+listening+wait,4)
    check(len(rows)==2 and exact_listener(rows,True)[4]=="321")
    rows6=tcp_parse(h6+v6,6)
    check(len(rows6)==1 and exact_listener(rows+rows6,False)[4]=="321")
    def rejects(call):
        try: call()
        except (ValueError,UnicodeError): return
        raise ValueError("synthetic malformed tcp data admitted")
    rejects(lambda: exact_listener(rows+rows6,True))
    rejects(lambda: exact_listener(tcp_parse(h4+listening.replace(b"0100007F:13AD",b"00000000:13AD"),4),True))
    for raw,family in ((b"",4),(b"bogus\n",4),(h6,4),(h4,6),(h4+listening[:-1],4),
                       (h4+listening.replace(b"0100007F:13AD",b"01:13AD"),4),
                       (h4+listening.replace(b" 0A ",b" ZZ "),4),
                       (h4+listening.replace(b" 321 ",b" abc "),4),
                       (h4+listening.replace(b" 321 ",b" 0 "),4),
                       (h4+b"0: BAD\n",4),(h4+b"z"*65536+b"\n",4)):
        rejects(lambda: tcp_parse(raw,family))
    print("QA_NS_TCP_PARSER_SYNTHETIC=PASS")

def server(pid, initial=False):
    # Exact foreground server owns the single IPv4 loopback listen socket.
    pid = str(pid)
    check(readlink_ns(pid, "net") == readlink_ns(os.getpid(), "net"))
    listener = exact_listener(tcp_rows(),initial)
    expect = "socket:[" + listener[4] + "]"
    owned = []
    for fd in pathlib.Path("/proc", pid, "fd").iterdir():
        try: owned.append(os.readlink(fd))
        except FileNotFoundError: continue
    check(expect in owned)

def port_wait(wait):
    deadline = time.monotonic() + (85 if wait else 1)
    while True:
        rows = tcp_rows()
        target = [r for r in rows if int(r[1].split(":")[1], 16) in PORTS]
        check(all(r[3] == "06" for r in target))  # TIME_WAIT only
        bound = False
        try:
            with ExitStack() as stack:
                for port in PORTS:
                    s = stack.enter_context(socket.socket(socket.AF_INET, socket.SOCK_STREAM))
                    s.bind(("127.0.0.1",port))
                    s6 = stack.enter_context(socket.socket(socket.AF_INET6, socket.SOCK_STREAM))
                    s6.setsockopt(socket.IPPROTO_IPV6,socket.IPV6_V6ONLY,1)
                    s6.bind(("::1",port))
                bound = True
        except OSError:
            if not target: raise
        if bound and not target:
            print("QA_NS_PORTS=5037_5562_5563_V4_V6_EXCLUSIVE")
            return
        check(wait and time.monotonic() < deadline)
        time.sleep(min(1, max(0, deadline - time.monotonic())))

class Wire:
    def __init__(self):
        self.deadline = time.monotonic()+7
        self.sock = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        self.sock.settimeout(2)
        try:
            self.sock.connect(("127.0.0.1",5037))
        except BaseException:
            self.sock.close()
            raise
    def __enter__(self): return self
    def __exit__(self,*_): self.sock.close()
    def timeout(self):
        remaining = self.deadline-time.monotonic()
        check(remaining > 0)
        self.sock.settimeout(min(remaining,2))
    def read(self,n):
        check(0 <= n <= 1048576)
        b = bytearray()
        while len(b) < n:
            self.timeout()
            part = self.sock.recv(min(8192,n-len(b)))
            check(bool(part))
            b.extend(part)
        return bytes(b)
    def request(self,text):
        encoded = text.encode("ascii")
        check(len(encoded) <= 512)
        self.timeout()
        self.sock.sendall(f"{len(encoded):04x}".encode("ascii")+encoded)
        check(self.read(4) == b"OKAY")
    def eof(self):
        self.timeout()
        check(self.sock.recv(1) == b"")

def devices():
    with Wire() as w:
        w.request("host:devices")
        raw_len = w.read(4)
        check(re.fullmatch(rb"[0-9a-fA-F]{4}",raw_len))
        length = int(raw_len,16)
        check(length <= 512)
        raw = w.read(length)
        check(raw in (b"", b"emulator-5562\tdevice\n", b"emulator-5562\toffline\n",
                      b"emulator-5562\tunauthorized\n"))
        print("EMPTY" if raw == b"" else raw.split(b"\t")[1].strip().decode("ascii").upper())
        w.eof()

def shell(key):
    check(key in FIXED)
    with Wire() as w:
        w.request("host:transport:"+SERIAL)
        w.request("shell,v2,raw:"+FIXED[key])
        stdout = bytearray()
        frames = 0
        while True:
            kind,length = struct.unpack("<BI",w.read(5))
            frames += 1
            check(frames <= 4096 and length <= 1048576-len(stdout))
            data = w.read(length)
            if kind == 1:
                stdout.extend(data)
            elif kind == 3:
                check(length == 1 and data == b"\0")
                break
            else:
                # No unknown packet or stderr admitted.
                raise ValueError("shell response refused")
        w.eof()
        text = stdout.decode("utf-8","strict").replace("\r","")
        check("\x00" not in text)
        # Raw guest content only as private command substitution to inner script.
        print(text, end="")

def main():
    mode,*args = sys.argv[1:]
    if mode=="fds" and not args: fds()
    elif mode=="ns" and len(args)==5: ns(*args)
    elif mode=="identity" and len(args)==1: identity(*args)
    elif mode=="lo" and not args: only_lo(False)
    elif mode=="topology" and not args: topology()
    elif mode=="server" and len(args)==1: server(*args)
    elif mode=="server" and len(args)==2 and args[1]=="initial": server(args[0], True)
    elif mode=="selftest" and not args: parser_selftest()
    elif mode=="ports" and args in (["pre"],["wait"]): port_wait(args==["wait"])
    elif mode=="devices" and not args: devices()
    elif mode=="shell" and len(args)==1: shell(*args)
    else: raise ValueError("unexpected mode")

if __name__ == "__main__":
    try: main()
    except Exception:
        print("QA_NS_HELPER=HOLD",file=sys.stderr)
        sys.exit(2)
