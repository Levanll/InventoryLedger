package cn.levanll.qa.recoverycontroller;

import android.app.Activity;
import android.app.Application;
import android.app.Instrumentation;
import android.content.ComponentName;
import android.content.pm.ApplicationInfo;
import android.content.pm.InstrumentationInfo;
import android.graphics.Rect;
import android.os.Bundle;
import android.os.Process;
import android.os.SystemClock;
import androidx.test.uiautomator.By;
import androidx.test.uiautomator.UiDevice;
import androidx.test.uiautomator.UiObject2;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Self-targeted disposable read-only UI witness. No input, shell, files or target app context. */
public final class ControllerInstrumentation extends Instrumentation {
    private static final String SELF = "cn.levanll.qa.recoverycontroller";
    private static final String GOOD = "QA Recovery Good";
    private static final String DENIED = "QA Recovery Denied";
    private String picker;
    private UiDevice device;

    private static void need(boolean ok) {
        if (!ok) throw new IllegalStateException("CONTROLLER_HOLD");
    }

    @Override public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        picker = arguments == null ? null : arguments.getString("expectedPickerPackage");
        start();
    }

    private void marker(String value) {
        Bundle b = new Bundle();
        b.putString("qa_controller", value);
        sendStatus(2, b);
    }

    private void self() throws Exception {
        need(SELF.equals(getContext().getPackageName()) && SELF.equals(getTargetContext().getPackageName()));
        need(SELF.equals(Application.getProcessName()));
        ApplicationInfo app = getContext().getApplicationInfo();
        need(app.uid == Process.myUid() && app.uid == getTargetContext().getApplicationInfo().uid);
        need((app.flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0 && (app.flags & ApplicationInfo.FLAG_TEST_ONLY) != 0);
        String[] packages = getContext().getPackageManager().getPackagesForUid(app.uid);
        need(packages != null && packages.length == 1 && SELF.equals(packages[0]));
        InstrumentationInfo info = getContext().getPackageManager().getInstrumentationInfo(
                new ComponentName(SELF, ControllerInstrumentation.class.getName()), 0);
        need(SELF.equals(info.packageName) && SELF.equals(info.targetPackage) &&
                info.targetProcesses == null && info.functionalTest);
    }

    private void owner() {
        need(picker != null && (picker.equals("com.android.documentsui") || picker.equals("com.google.android.documentsui")));
        need(picker.equals(device.getCurrentPackageName()) && device.getDisplayWidth() == 1080 && device.getDisplayHeight() == 1920);
    }

    private Rect box(UiObject2 node) {
        need(picker.equals(node.getApplicationPackage()));
        Rect r = new Rect(node.getVisibleBounds());
        need(r.left >= 0 && r.top >= 0 && r.right <= 1080 && r.bottom <= 1920 && !r.isEmpty());
        return r;
    }

    private boolean resource(UiObject2 node, String name) {
        String value = node.getResourceName();
        return ("com.android.documentsui:id/" + name).equals(value) ||
                ("com.google.android.documentsui:id/" + name).equals(value);
    }

    private UiObject2 uniqueResource(String name) {
        owner();
        List<UiObject2> nodes = new ArrayList<>();
        nodes.addAll(device.findObjects(By.pkg(picker).res("com.android.documentsui:id/" + name)));
        nodes.addAll(device.findObjects(By.pkg(picker).res("com.google.android.documentsui:id/" + name)));
        need(nodes.size() == 1);
        UiObject2 node = nodes.get(0);
        box(node);
        owner();
        return node;
    }

    private Rect openList() {
        owner();
        List<UiObject2> show = device.findObjects(By.pkg(picker).desc("Show roots"));
        need(show.size() == 1 && show.get(0).isEnabled() && show.get(0).isClickable());
        box(show.get(0));
        need(device.findObjects(By.pkg(picker).desc("Hide roots")).isEmpty());
        uniqueResource("toolbar");
        uniqueResource("container_roots");
        uniqueResource("drawer_roots");
        uniqueResource("roots_toolbar");
        UiObject2 list = uniqueResource("roots_list");
        need("android.widget.ListView".equals(list.getClassName()) && list.isEnabled());
        return box(list);
    }

    private static final class Row {
        final Rect box;
        final int depth;
        final String role;
        Row(Rect box, int depth, String role) {
            this.box = box; this.depth = depth; this.role = role;
        }
        boolean same(Row other) {
            return box.equals(other.box) && depth == other.depth && role.equals(other.role);
        }
    }

    private Row row(String title, Rect listBounds) {
        owner();
        List<UiObject2> labels = device.findObjects(By.pkg(picker).text(title));
        need(labels.size() == 1);
        UiObject2 label = labels.get(0);
        need("android.widget.TextView".equals(label.getClassName()) &&
                "android:id/title".equals(label.getResourceName()) && label.isEnabled() && !label.isClickable());
        Rect lb = box(label);
        UiObject2 node = label;
        for (int depth = 0; depth <= 3 && node != null; depth++, node = node.getParent()) {
            need(picker.equals(node.getApplicationPackage()) && node.isEnabled());
            if (node.isClickable()) {
                need(depth > 0 && !resource(node, "roots_list"));
                String klass = node.getClassName();
                String role = "android.widget.LinearLayout".equals(klass) ? "LINEAR_LAYOUT" :
                        "com.android.documentsui.sidebar.RootItemView".equals(klass) ? "ROOT_ITEM_VIEW" : "OTHER";
                need(!"OTHER".equals(role));
                String id = node.getResourceName();
                need(id == null || id.isEmpty() || resource(node, "item_root"));
                Rect rb = box(node);
                need(rb.contains(lb) && listBounds.contains(rb) && rb.height() < 960);
                UiObject2 parent = node.getParent();
                need(parent != null && resource(parent, "roots_list") &&
                        "android.widget.ListView".equals(parent.getClassName()) && parent.isEnabled() &&
                        box(parent).equals(listBounds));
                owner();
                return new Row(rb, depth, role);
            }
        }
        throw new IllegalStateException("CONTROLLER_HOLD");
    }

    private Row[] observe() {
        Rect list = openList();
        Row a = row(GOOD, list), b = row(DENIED, list);
        need(!Rect.intersects(a.box, b.box) && openList().equals(list));
        owner();
        return new Row[]{a,b};
    }

    @Override public void onStart() {
        Bundle end = new Bundle();
        try {
            self();
            device = UiDevice.getInstance(this);
            owner();
            marker("READY");
            SystemClock.sleep(8000);
            self();
            Row[] first = observe();
            marker("OBS1;" + first[0].role + ";" + first[0].depth + ";" + first[1].role + ";" + first[1].depth);
            SystemClock.sleep(8000);
            self();
            Row[] second = observe();
            need(first[0].same(second[0]) && first[1].same(second[1]));
            marker("OBS2;" + second[0].role + ";" + second[0].depth + ";" + second[1].role + ";" + second[1].depth);
            SystemClock.sleep(8000);
            self(); owner();
            end.putString("qa_controller_terminal", "READ_ONLY_WITNESS");
            finish(Activity.RESULT_OK, end);
        } catch (Throwable failure) {
            end.putString("qa_controller_terminal", "HOLD");
            finish(Activity.RESULT_CANCELED, end);
        }
    }
}
