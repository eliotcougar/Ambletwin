package io.github.eliotcougar.ambletwin;

import android.app.Activity;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.widget.Button;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.TextView;

import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

abstract class CollectionScreenActivity extends Activity {
    static final int SURFACE = 0xFFFCFDF9;
    static final int SOFT = 0xFFEFF3EB;
    static final int OUTLINE = 0xFFD8E2D8;
    static final int INK = 0xFF162D25;
    static final int MUTED = 0xFF4C6258;
    static final int GREEN = 0xFF16664E;
    static final int MINT = 0xFFDDF3E5;

    final LinearLayout titleBar(int titleRes, int backRes, Button trailingAction) {
        LinearLayout toolbar = new LinearLayout(this);
        toolbar.setGravity(Gravity.CENTER_VERTICAL);
        ImageButton back = new ImageButton(this);
        back.setImageDrawable(new LineIcon(LineIcon.Symbol.BACK, INK));
        back.setPadding(dp(12), dp(12), dp(12), dp(12));
        back.setScaleType(ImageButton.ScaleType.FIT_CENTER);
        back.setBackground(surface(SOFT, 16, 0x2616664E));
        if (getResources().getConfiguration().getLayoutDirection() == View.LAYOUT_DIRECTION_RTL) {
            back.setRotation(180);
        }
        back.setContentDescription(getString(backRes));
        back.setOnClickListener(view -> finish());
        toolbar.addView(back, new LinearLayout.LayoutParams(dp(48), dp(48)));

        TextView title = label(24, INK, true);
        title.setText(titleRes);
        if (Build.VERSION.SDK_INT >= 28) {
            title.setAccessibilityHeading(true);
        }
        LinearLayout.LayoutParams titleParams = new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1);
        titleParams.setMarginStart(dp(12));
        titleParams.setMarginEnd(dp(8));
        toolbar.addView(title, titleParams);
        if (trailingAction != null) toolbar.addView(trailingAction, new LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT));
        return toolbar;
    }

    final void configureInsets(View root) {
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
            // Android 13 needs the decor installed before querying the window controller.
            getWindow().getDecorView();
            WindowInsetsController controller = getWindow().getInsetsController();
            if (controller != null) {
                int appearance = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                        | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                controller.setSystemBarsAppearance(appearance, appearance);
            }
            root.setOnApplyWindowInsetsListener((view, insets) -> {
                var bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
                return insets;
            });
        }
    }

    final Button action(int id, int background, int color) {
        Button button = new Button(this, null, android.R.attr.borderlessButtonStyle);
        button.setId(id);
        button.setAllCaps(false);
        button.setTextColor(color);
        button.setMaxLines(2);
        button.setEllipsize(TextUtils.TruncateAt.END);
        button.setMinHeight(dp(48));
        button.setPadding(dp(14), dp(4), dp(14), dp(4));
        int ripple = color == 0xFFFFFFFF ? 0x33FFFFFF : 0x2616664E;
        button.setBackground(surface(background, 16, ripple));
        return button;
    }

    final RippleDrawable surface(int color, int radius, int ripple) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(radius));
        return new RippleDrawable(ColorStateList.valueOf(ripple), shape, null);
    }

    final TextView label(int size, int color, boolean bold) {
        TextView label = new TextView(this);
        label.setTextSize(size);
        label.setTextColor(color);
        if (bold) {
            label.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        }
        return label;
    }

    final LinearLayout column() {
        LinearLayout view = new LinearLayout(this);
        view.setOrientation(LinearLayout.VERTICAL);
        return view;
    }

    final boolean wideLayout() {
        return getResources().getConfiguration().screenWidthDp >= 600;
    }

    final int dp(int size) {
        return Math.round(size * getResources().getDisplayMetrics().density);
    }
}
