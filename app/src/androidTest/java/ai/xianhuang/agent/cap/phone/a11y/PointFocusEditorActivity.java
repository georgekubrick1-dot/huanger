package ai.xianhuang.agent.cap.phone.a11y;

import android.app.Activity;
import android.content.Context;
import android.os.Bundle;
import android.view.MotionEvent;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;

/** A consumed touch can leave input focus in another visible editor. */
public class PointFocusEditorActivity extends Activity {
    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        EditText target = new TouchConsumingEditor(this);
        target.setText("Target original");
        target.setLongClickable(false);
        root.addView(target);
        EditText focused = new EditText(this);
        focused.setText("Focused original");
        root.addView(focused);
        setContentView(root);
        focused.requestFocus();
    }

    /** Called when the target has consumed a touch. */
    protected void onTargetTouched(View target) {
    }

    private final class TouchConsumingEditor extends EditText {
        TouchConsumingEditor(Context context) {
            super(context);
        }

        @Override public boolean onTouchEvent(MotionEvent event) {
            if (event.getActionMasked() == MotionEvent.ACTION_UP) onTargetTouched(this);
            return true;
        }
    }
}
