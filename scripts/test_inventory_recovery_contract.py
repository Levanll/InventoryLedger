"""Synthetic-only tests; no files, SQLite, network or app."""
import copy
import hashlib
import json
import unittest
from inventory_recovery_contract import (FORMAT, TABLES, AUTO, MAX_BYTES, MAX_ROWS,
    MAX_TEXT_BYTES, MAX_DEPTH, LONG_MIN, LONG_MAX, InvalidSnapshot, long_value,
    real_bits, real_value, text_value, canonical, encode_snapshot, decode_snapshot, restore_preflight)

def sample():
    ts = "1760000000000"
    def cat(id, name, parent, depth):
        return dict(id=id,name=name,parent_id=parent,depth=depth,source="user",icon=None,sort=100,created_at=ts)
    def item(id, category, quantity, deleted):
        return dict(id=id,name="Synthetic 茶",spec="100 g",unit="g",barcode="QA0001",
                    category_id=category,quantity=real_bits(quantity),low_threshold=real_bits(-0.0),
                    image_uri="content://synthetic/opaque" if deleted else None,note="Synthetic only\n备注",
                    expiry_enabled=False,production_date=None,shelf_life_days=None,
                    created_at=ts,updated_at=ts,deleted_at=deleted)
    def record(id,item_id,kind,delta,before,after,ref=None,reason=None):
        return dict(id=id,item_id=item_id,type=kind,delta=real_bits(delta),
                    before_qty=real_bits(before),after_qty=real_bits(after),batch_id=None,
                    reason=reason,note="Synthetic record",reverted_by=ref,created_at=ts)
    tables = {
        "category":[cat("1","Synthetic root",None,1),cat("2","Synthetic root",None,1),
                    cat("3","Synthetic sub","1",2)],
        "item":[item("11","3",2.5,None),item("9007199254740993","77",0.0,ts)],
        "stock_record":[record("21","11","IN",1.0,0.0,1.0,"22"),
                        record("22","11","OUT",-1.0,1.0,0.0,reason="REVERT"),
                        record("23","11","ADJUST",2.5,0.0,2.5),
                        record("24","9007199254740993","IN",1.0,0.0,1.0)],
        "category_rule":[dict(id="31",token="qa",category_id="77",weight=real_bits(1.0),
                             source="learned",hit_count=1,updated_at=ts)],
        "form_memo":[dict(key="last_category_id",value="77",updated_at=ts),
                     dict(key="seed_version",value="2",updated_at=ts),
                     dict(key="\uE000",value="\x00\b\t\n\f\r\x1f\\\"",updated_at=ts),
                     dict(key="\U00010000",value="Synthetic supplementary key",updated_at=ts)],
        "barcode_memo":[dict(id="41",barcode="QA0001",name="Synthetic 茶",brand=None,spec="100 g",
                             category_id="77",hit_count=1,source="local",updated_at=ts)],
    }
    return dict(format=FORMAT,format_version=1,room_schema=4,created_at=ts,app_version="synthetic",
                counts={k:len(v) for k,v in tables.items()},
                sequences={"category":"77","item":"9007199254740994","stock_record":"24",
                           "category_rule":"31","barcode_memo":"41"},tables=tables)

def pack_unsafe(payload):
    # Digest matching a malformed payload is not proof of validity.
    return canonical({"payload":payload,"sha256":hashlib.sha256(canonical(payload)).hexdigest()})

class SnapshotTests(unittest.TestCase):
    def test_roundtrip(self):
        p=sample()
        raw=encode_snapshot(p)
        decoded,w=decode_snapshot(raw)
        self.assertEqual(decoded,p)
        self.assertEqual(json.loads(raw)["sha256"],"11a8498ea9f168285bde42f80c6a2a33353936f3db198f4dd733dc9782a65aff")
        self.assertEqual(encode_snapshot(decoded),raw)
        self.assertEqual(w,{"opaque_image_uri":1,"stale_barcode_memo_category":1,
                            "stale_category_rule_category":1,"stale_item_category":1,
                            "stale_last_category":1})
        self.assertEqual(decoded["tables"]["item"][1]["id"],"9007199254740993")
        self.assertEqual(real_bits(real_value(decoded["tables"]["item"][0]["low_threshold"])),"8000000000000000")
        self.assertEqual(set(decoded["tables"]),set(TABLES))
    def test_empty_roundtrip(self):
        p=sample()
        p["tables"]={k:[] for k in TABLES}
        p["counts"]={k:0 for k in TABLES}
        p["sequences"]={k:"0" for k in AUTO}
        self.assertEqual(decode_snapshot(encode_snapshot(p)),(p,{}))
    def test_shape_and_integrity_rejections(self):
        raw=encode_snapshot(sample())
        cases=[
            ("empty", b""),("truncated",raw[:-1]),("bad utf8",b"\xff"),
            ("duplicate",b'{"payload":{},"payload":{},"sha256":""}'),
            ("nested duplicate",b'{"payload":{"x":1,"x":2},"sha256":""}'),
            ("oversize",b" "* (MAX_BYTES+1)),("depth",b"["*(MAX_DEPTH+1)),
            ("float",b'{"x":1.5}'),("NaN",b'{"x":NaN}'),
            ("Infinity",b'{"x":Infinity}'),("big int",b'{"x":123456789012345678901234}'),
            ("tampered",raw.replace(b"Synthetic root",b"Synthetic boot",1)),
            ("envelope extra",raw[:-1]+b',"extra":0}'),
        ]
        for name,b in cases:
            with self.subTest(name=name), self.assertRaises(InvalidSnapshot):
                decode_snapshot(b)
    def test_payload_rejections_with_recomputed_digest(self):
        def change(path,val):
            def apply(p):
                cur=p
                for x in path[:-1]:cur=cur[x]
                cur[path[-1]]=val
            return apply
        T="tables"
        cases=[
          ("wrong format",change(["format"],"inventory-summary")),
          ("wrong version",change(["format_version"],2)),
          ("bool version",change(["format_version"],True)),
          ("schema",change(["room_schema"],5)),
          ("bad count",change(["counts","item"],0)),
          ("bool count",change(["counts","item"],True)),
          ("missing table",lambda p:p[T].pop("form_memo")),
          ("extra table",change([T,"sqlite_master"],[])),
          ("duplicate id",change([T,"category",1,"id"],"1")),
          ("unordered primary",lambda p:p[T]["item"].reverse()),
          ("leading zero id",change([T,"item",0,"id"],"011")),
          ("id overflow",change([T,"item",0,"id"],"9223372036854775808")),
          ("negative id",change([T,"item",0,"id"],"-11")),
          ("zero id",change([T,"item",0,"id"],"0")),
          ("noncanonical long",change([T,"item",0,"created_at"],"-0")),
          ("sequence low",change(["sequences","item"],"11")),
          ("missing required field",lambda p:p[T]["item"][0].pop("note")),
          ("extra field",change([T,"item",0,"sql"],"DROP TABLE item")),
          ("nonnullable null",change([T,"item",0,"name"],None)),
          ("invalid boolean",change([T,"item",0,"expiry_enabled"],1)),
          ("int bool",change([T,"category",0,"depth"],True)),
          ("int range",change([T,"category",0,"sort"],2147483648)),
          ("real NaN",change([T,"item",0,"quantity"],"7ff8000000000000")),
          ("real inf",change([T,"item",0,"quantity"],"7ff0000000000000")),
          ("real uppercase",change([T,"item",0,"quantity"],"3FF0000000000000")),
          ("real nonhex",change([T,"item",0,"quantity"],"not a number")),
          ("large text",change([T,"item",0,"note"],"x"*(MAX_TEXT_BYTES+1))),
          ("missing parent",change([T,"category",2,"parent_id"],"99")),
          ("cycle",change([T,"category",0,"parent_id"],"3")),
          ("depth range",change([T,"category",0,"depth"],4)),
          ("missing record item",change([T,"stock_record",0,"item_id"],"999")),
          ("missing revert",change([T,"stock_record",0,"reverted_by"],"999")),
          ("cross item revert",change([T,"stock_record",0,"reverted_by"],"24")),
          ("revert cycle",change([T,"stock_record",1,"reverted_by"],"21")),
          ("unknown record type",change([T,"stock_record",0,"type"],"DELETE")),
        ]
        for label, mutate in cases:
            p=sample();mutate(p)
            with self.subTest(case=label), self.assertRaises(InvalidSnapshot):
                decode_snapshot(pack_unsafe(p))
    def test_unique_indexes_and_depth(self):
        p=sample()
        d=copy.deepcopy(p["tables"]["category"][2]);d["id"]="4"
        p["tables"]["category"].append(d);p["counts"]["category"]+=1
        with self.assertRaisesRegex(InvalidSnapshot,"unique_category"):
            encode_snapshot(p)
        for name,col in (("category_rule","token"),("barcode_memo","barcode")):
            p=sample(); d=copy.deepcopy(p["tables"][name][0]); d["id"]="99"
            p["sequences"][name]="99";p["tables"][name].append(d);p["counts"][name]+=1
            with self.subTest(name=name), self.assertRaisesRegex(InvalidSnapshot,"unique_"+name):
                encode_snapshot(p)
    def test_warnings_without_mutation(self):
        p=sample();p["tables"]["category"][2]["depth"]=1
        p["tables"]["item"][0]["expiry_enabled"]=True
        p["tables"]["item"][0]["quantity"]=real_bits(-0.5)
        p["tables"]["stock_record"][0]["after_qty"]=real_bits(-0.5)
        before=copy.deepcopy(p);v,w=decode_snapshot(encode_snapshot(p))
        self.assertEqual(v,before);self.assertEqual(p,before)
        for k in ["category_depth_mismatch","incomplete_expiry","negative_item_quantity","negative_record_balance"]:
            self.assertEqual(w[k],1)
        self.assertEqual(restore_preflight(p)["blockers"],{k:1 for k in ["category_depth_mismatch", "incomplete_expiry", "negative_item_quantity", "negative_record_balance"]})
    def test_limits_and_tree_depth(self):
        p=sample();p["tables"]["category"]=[p["tables"]["category"][0]]*(MAX_ROWS+1)
        p["counts"]["category"]=MAX_ROWS+1
        with self.assertRaisesRegex(InvalidSnapshot,"rows_limit"):encode_snapshot(p)
        p=sample(); template=p["tables"]["item"][0]
        p["tables"]["item"]=[dict(template,id=str(i+100),note="a"*MAX_TEXT_BYTES) for i in range(130)]
        p["tables"]["stock_record"]=[];p["counts"]["item"]=130;p["counts"]["stock_record"]=0
        with self.assertRaisesRegex(InvalidSnapshot,"byte_limit"):encode_snapshot(p)
        p=sample(); a=copy.deepcopy(p["tables"]["category"][2]);a.update(id="4",parent_id="3",depth=3)
        b=copy.deepcopy(a);b.update(id="5",parent_id="4")
        p["tables"]["category"] += [a,b];p["counts"]["category"]+=2
        with self.assertRaisesRegex(InvalidSnapshot,"category_tree_depth"):encode_snapshot(p)
    def test_restore_preflight_blocks_future_binding_and_id_exhaustion(self):
        p=sample()
        self.assertFalse(restore_preflight(p)["blocked_by_contract"])
        p["sequences"]["category"]="3"
        before=copy.deepcopy(p)
        b=restore_preflight(p)["blockers"]
        self.assertEqual(b,{"future_category_binding_item":1,"future_category_binding_category_rule":1,
                            "future_category_binding_barcode_memo":1,"future_category_binding_last_memo":1})
        self.assertEqual(decode_snapshot(encode_snapshot(p))[0],before)
        self.assertEqual(p,before)
        for name in AUTO:
            p=sample();p["sequences"][name]=str(LONG_MAX)
            self.assertEqual(restore_preflight(p)["blockers"],{"exhausted_sequence_"+name:1})
    def test_restore_preflight_seed_and_threshold_memos(self):
        for seed in (None,"1","02","garbage","3","2147483648"):
            p=sample()
            rows=p["tables"]["form_memo"]
            if seed is None:
                rows[:]=[r for r in rows if r["key"]!="seed_version"]
                p["counts"]["form_memo"]-=1
            else:
                next(r for r in rows if r["key"]=="seed_version")["value"]=seed
            before=copy.deepcopy(p)
            self.assertEqual(restore_preflight(p)["blockers"],{"unsupported_seed_version":1})
            self.assertEqual(decode_snapshot(encode_snapshot(p))[0],before)
        for threshold in ("NaN","+NaN","Infinity","-Infinity","1e999","0x1.0p1024",
                          "garbage","-1"," 2 ","1_000","1f"):
            p=sample()
            p["tables"]["form_memo"].insert(0,dict(key="default_low_threshold",
                  value=threshold,updated_at=p["created_at"]))
            p["counts"]["form_memo"]+=1
            before=copy.deepcopy(p)
            self.assertEqual(restore_preflight(p)["blockers"],{"unsupported_default_threshold":1})
            self.assertEqual(decode_snapshot(encode_snapshot(p))[0],before)
        for threshold in ("0","-0.0","2.5","1e-3"):
            p=sample();p["tables"]["form_memo"].insert(0,dict(key="default_low_threshold",
                  value=threshold,updated_at=p["created_at"]))
            p["counts"]["form_memo"]+=1
            self.assertFalse(restore_preflight(p)["blocked_by_contract"])
        p=sample();p["tables"]["form_memo"][0]["value"]="099"
        self.assertEqual(restore_preflight(p)["blockers"],{"unsupported_last_category_memo":1})
    def test_unicode_canonical_parity_vector(self):
        p=sample(); raw=encode_snapshot(p); decoded,_=decode_snapshot(raw)
        keys=[r["key"] for r in decoded["tables"]["form_memo"]]
        self.assertEqual(keys[-2:],["\uE000","\U00010000"])
        p["tables"]["form_memo"][-2:]=reversed(p["tables"]["form_memo"][-2:])
        with self.assertRaisesRegex(InvalidSnapshot,"row_order"):encode_snapshot(p)
        actual=canonical({"\U00010000":"supplementary","\uE000":"\x00\b\t\n\f\r\x1f"})
        self.assertEqual(actual, ('{"\uE000":"\\u0000\\b\\t\\n\\f\\r\\u001f","\U00010000":"supplementary"}').encode())
    def test_long_and_real_exact(self):
        for n in (LONG_MIN,LONG_MAX,0,-1,9007199254740993):
            self.assertEqual(long_value(str(n)),n)
        for f in (0.0,-0.0,1e-300,1e300,0.1):
            self.assertEqual(real_bits(real_value(real_bits(f))),real_bits(f))
        with self.assertRaises(InvalidSnapshot):real_bits(float("inf"))
        with self.assertRaises(InvalidSnapshot):text_value("\ud800")

if __name__ == "__main__":
    unittest.main(verbosity=2)
