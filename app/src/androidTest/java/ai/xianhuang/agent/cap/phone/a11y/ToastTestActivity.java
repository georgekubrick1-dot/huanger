package ai.xianhuang.agent.cap.phone.a11y;

import android.app.Activity;
import android.graphics.PixelFormat;
import android.os.Bundle;
import android.view.Gravity;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/** 点了页面不动、只弹一条提示条的页面(航旅纵横查不到航班就是这样);drawn = 不用系统 Toast,自己加一个小窗口。只在测试包里。 */
public class ToastTestActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        TextView text = new TextView(this);
        text.setText("query");
        text.setTextSize(32f);
        text.setGravity(Gravity.CENTER);
        text.setClickable(true);
        text.setOnClickListener(v -> {
            if (getIntent().getBooleanExtra("drawn", false)) drawToast("no matching result");
            else Toast.makeText(this, "no matching result", Toast.LENGTH_SHORT).show();
        });
        setContentView(text, new ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private void drawToast(String message) {
        LinearLayout box = new LinearLayout(this);
        TextView text = new TextView(this);
        text.setText(message);
        box.addView(text);
        WindowManager.LayoutParams p = new WindowManager.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.LAST_APPLICATION_WINDOW,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT);
        p.gravity = Gravity.CENTER;
        getWindowManager().addView(box, p);
        box.postDelayed(() -> getWindowManager().removeView(box), 2000);
    }
}
