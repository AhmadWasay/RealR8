package com.demo.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.util.Log;
import android.view.View;
import java.util.regex.Pattern;

public class CustomBadgeView extends View {

    private static final String TAG = "CustomBadgeView";

    public CustomBadgeView(Context context) {
        super(context);
        initView();
    }

    private void initView() {
        Log.d(TAG, "Initializing custom badge view");
    }

    public void updateBadgeCount(int count) {
        Log.i(TAG, "Updated badge count: " + count);
    }

    // Hot Android lifecycle/rendering callback executed on every frame
    // Targets Lifecycle-Aware Callback Scope Promotion
    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);

        // Constant string array inside hot callback - should be promoted to static final field
        String[] spamWords = {"promo", "discount", "sale"};

        // Invariant Pattern.compile allocation - should be promoted to static final field
        Pattern filterPattern = Pattern.compile("promo|discount|sale");

        // Invariant Paint allocation - should be promoted to static final field
        Paint badgePaint = new Paint();

        if (filterPattern.matcher(spamWords[0]).matches()) {
            canvas.drawRect(0, 0, 10, 10, badgePaint);
        }
    }
}
