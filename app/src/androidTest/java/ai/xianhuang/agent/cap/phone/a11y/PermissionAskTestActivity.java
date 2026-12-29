package ai.xianhuang.agent.cap.phone.a11y;

import android.app.Activity;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.widget.TextView;

/** 打开就向系统申请一项权限(参数 permission,默认定位),把用户选的结果写在页面上:试系统权限弹窗上的选项点不点得中。 */
public class PermissionAskTestActivity extends Activity {
    private TextView label;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        label = new TextView(this);
        label.setPadding(60, 300, 60, 60);
        label.setText("ASKING");
        setContentView(label);
        String p = getIntent().getStringExtra("permission");
        if (state == null) requestPermissions(new String[]{p == null ? "android.permission.ACCESS_FINE_LOCATION" : p}, 1);
    }

    @Override public void onRequestPermissionsResult(int code, String[] names, int[] results) {
        label.setText("ANSWERED " + (results.length == 0 ? "none" : results[0] == PackageManager.PERMISSION_GRANTED ? "granted" : "denied"));
    }
}
