package ai.xianhuang.agent.cap.phone.a11y;

import android.view.Gravity;
import android.view.View;
import android.widget.PopupWindow;
import android.widget.TextView;

/** The touch also opens the app's own small window, which takes no focus: focus stays in the other editor. */
public class PointFocusPopupActivity extends PointFocusEditorActivity {
    private PopupWindow popup;

    @Override protected void onTargetTouched(View target) {
        if (popup != null) return;
        TextView text = new TextView(this);
        text.setText("Popup");
        popup = new PopupWindow(text, 300, 120, false);
        popup.showAtLocation(target, Gravity.CENTER, 0, 0);
    }

    @Override protected void onDestroy() {
        if (popup != null) popup.dismiss();
        super.onDestroy();
    }
}
