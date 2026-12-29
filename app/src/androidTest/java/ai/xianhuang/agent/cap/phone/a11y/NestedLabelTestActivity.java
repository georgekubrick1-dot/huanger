package ai.xianhuang.agent.cap.phone.a11y;

import android.app.Activity;
import android.os.Bundle;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/** 只在测试包里:里外两层同名的「展开」(抖音那种),和没有资源 ID、热词会自己换的搜索框(闲鱼、转转那种)。 */
public class NestedLabelTestActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(60, 240, 60, 60);
        TextView state = label("状态:没点");
        TextView search = label("热词甲");
        search.setClickable(true);
        search.setOnClickListener(v -> state.setText("状态:点了搜索框"));
        FrameLayout outer = new FrameLayout(this);
        outer.setContentDescription("展开");
        outer.setClickable(true);
        outer.setOnClickListener(v -> state.setText("状态:已展开"));
        TextView inner = label("展开");
        inner.setClickable(true);
        inner.setOnClickListener(v -> state.setText("状态:已展开"));
        outer.addView(inner);
        root.addView(label("页面标题"));
        root.addView(search, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 160));
        root.addView(label("第一行说明"));
        root.addView(outer, new LinearLayout.LayoutParams(400, 160));
        root.addView(label("第二行说明"));
        root.addView(state);
        setContentView(root);
        // 点「换热词」的时机由用例定:收到新的 Intent 才换
        this.search = search;
    }

    private TextView search;

    @Override
    protected void onNewIntent(android.content.Intent intent) {
        super.onNewIntent(intent);
        search.setText("热词乙");
    }

    private TextView label(String text) {
        TextView v = new TextView(this);
        v.setText(text);
        v.setTextSize(20f);
        return v;
    }
}
