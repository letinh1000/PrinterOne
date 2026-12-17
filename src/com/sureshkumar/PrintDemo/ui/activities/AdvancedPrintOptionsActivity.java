package com.sureshkumar.PrintDemo.ui.activities;

import android.app.Activity;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.print.PrintJobInfo;
import android.printservice.PrintService;
import android.view.Gravity;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.TextView;
import com.sureshkumar.PrintDemo.R;
import com.sureshkumar.PrintDemo.services.PrintOptions;

/**
 * Advanced Print Options ("Tùy chọn khác") launched directly from Android's native Print UI
 * (Chrome, Gmail, Photos, PDF viewers, etc.) when PrinterOne is selected.
 */
public class AdvancedPrintOptionsActivity extends Activity {

    public static final String OPT_PAGE_FILTER = "opt_page_filter";
    public static final String OPT_REVERSE_ORDER = "opt_reverse_order";
    public static final String OPT_SCALE_MODE = "opt_scale_mode";
    public static final String OPT_DITHER_MODE = "opt_dither_mode";
    public static final String OPT_BRIGHTNESS = "opt_brightness";
    public static final String OPT_FAST_MODE = "opt_fast_mode";

    private PrintJobInfo mJobInfo;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        mJobInfo = getIntent().getParcelableExtra(PrintService.EXTRA_PRINT_JOB_INFO);

        int initPageFilter = 0;
        int initReverse = 0;
        int initScale = 0;
        int initDither = PrintOptions.DITHER_FLOYD_STEINBERG;
        int initBrightness = 0;
        int initFast = 0;

        if (mJobInfo != null && Build.VERSION.SDK_INT >= 24) {
            if (mJobInfo.hasAdvancedOption(OPT_PAGE_FILTER)) initPageFilter = mJobInfo.getAdvancedIntOption(OPT_PAGE_FILTER);
            if (mJobInfo.hasAdvancedOption(OPT_REVERSE_ORDER)) initReverse = mJobInfo.getAdvancedIntOption(OPT_REVERSE_ORDER);
            if (mJobInfo.hasAdvancedOption(OPT_SCALE_MODE)) initScale = mJobInfo.getAdvancedIntOption(OPT_SCALE_MODE);
            if (mJobInfo.hasAdvancedOption(OPT_DITHER_MODE)) initDither = mJobInfo.getAdvancedIntOption(OPT_DITHER_MODE);
            if (mJobInfo.hasAdvancedOption(OPT_BRIGHTNESS)) initBrightness = mJobInfo.getAdvancedIntOption(OPT_BRIGHTNESS);
            if (mJobInfo.hasAdvancedOption(OPT_FAST_MODE)) initFast = mJobInfo.getAdvancedIntOption(OPT_FAST_MODE);
        }

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(0xFFF6F8FA);
        scroll.setFillViewport(true);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(44, 48, 44, 40);
        scroll.addView(root);

        TextView tvTitle = new TextView(this);
        tvTitle.setText("Tùy chọn in nâng cao (PrinterOne)");
        tvTitle.setTextColor(0xFF0F172A);
        tvTitle.setTextSize(18f);
        tvTitle.setTypeface(null, android.graphics.Typeface.BOLD);
        tvTitle.setPadding(0, 0, 0, 16);
        root.addView(tvTitle);

        // 1. Manual Duplex / Page Filter
        root.addView(makeLabel("In 2 mặt thủ công (Manual Duplex):"));
        final Spinner spPageFilter = new Spinner(this);
        spPageFilter.setAdapter(new ArrayAdapter<String>(this, android.R.layout.simple_spinner_dropdown_item,
                new String[]{
                        PrintOptions.getPageFilterName(PrintOptions.PAGE_FILTER_ALL),
                        PrintOptions.getPageFilterName(PrintOptions.PAGE_FILTER_ODD),
                        PrintOptions.getPageFilterName(PrintOptions.PAGE_FILTER_EVEN)
                }));
        spPageFilter.setSelection(Math.max(0, Math.min(2, initPageFilter)));
        root.addView(spPageFilter);

        // 2. Scaling / Margin
        root.addView(makeLabel("Tỉ lệ ảnh trong khổ giấy:"));
        final Spinner spScale = new Spinner(this);
        spScale.setAdapter(new ArrayAdapter<String>(this, android.R.layout.simple_spinner_dropdown_item,
                new String[]{
                        PrintOptions.getScaleModeName(PrintOptions.SCALE_FIT_MARGIN),
                        PrintOptions.getScaleModeName(PrintOptions.SCALE_FIT_NO_MARGIN),
                        PrintOptions.getScaleModeName(PrintOptions.SCALE_CROP_FILL),
                        PrintOptions.getScaleModeName(PrintOptions.SCALE_BINDING_WIDE)
                }));
        spScale.setSelection(Math.max(0, Math.min(3, initScale)));
        root.addView(spScale);

        TextView tvCropHint = new TextView(this);
        tvCropHint.setText("Mẹo: Nếu bản xem trước từ Thư viện ảnh Android tự cắt mất đầu/cuối ảnh dài, hãy chọn Chia sẻ (Share) → PrinterOne để in trọn vẹn 100% ảnh vừa khổ giấy.");
        tvCropHint.setTextColor(0xFF64748B);
        tvCropHint.setTextSize(11.5f);
        tvCropHint.setPadding(0, 4, 0, 8);
        root.addView(tvCropHint);

        // 3. Dithering
        root.addView(makeLabel("Thuật toán xử lý ảnh (Dithering):"));
        final Spinner spDither = new Spinner(this);
        spDither.setAdapter(new ArrayAdapter<String>(this, android.R.layout.simple_spinner_dropdown_item,
                new String[]{
                        PrintOptions.getDitherName(PrintOptions.DITHER_FLOYD_STEINBERG),
                        PrintOptions.getDitherName(PrintOptions.DITHER_ORDERED_BAYER),
                        PrintOptions.getDitherName(PrintOptions.DITHER_THRESHOLD),
                        PrintOptions.getDitherName(PrintOptions.DITHER_PHOTO_JJN)
                }));
        spDither.setSelection(Math.max(0, Math.min(3, initDither)));
        root.addView(spDither);

        // 4. Brightness SeekBar (-40 to +40)
        final TextView tvBrightLabel = makeLabel("Độ sáng bản in: " + (initBrightness >= 0 ? "+" : "") + initBrightness + "%");
        root.addView(tvBrightLabel);

        final SeekBar sbBrightness = new SeekBar(this);
        sbBrightness.setMax(80); // 0..80 mapped to -40..+40
        sbBrightness.setProgress(Math.max(0, Math.min(80, initBrightness + 40)));
        sbBrightness.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                int val = progress - 40;
                tvBrightLabel.setText("Độ sáng bản in: " + (val >= 0 ? "+" : "") + val + "%");
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {}
        });
        root.addView(sbBrightness);

        // 5. Reverse order & Fast mode checkboxes
        final CheckBox cbReverse = new CheckBox(this);
        cbReverse.setText("In ngược thứ tự (từ trang cuối về trang đầu)");
        cbReverse.setChecked(initReverse != 0);
        cbReverse.setPadding(0, 14, 0, 6);
        root.addView(cbReverse);

        final CheckBox cbFastMode = new CheckBox(this);
        cbFastMode.setText("Chế độ nhanh 150 DPI (Tiết kiệm RAM cho PDF lớn)");
        cbFastMode.setChecked(initFast != 0);
        root.addView(cbFastMode);

        // Action Buttons
        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setGravity(Gravity.END);
        btnRow.setPadding(0, 32, 0, 0);

        Button btnCancel = new Button(this);
        btnCancel.setText("Hủy");
        btnCancel.setAllCaps(false);
        btnCancel.setBackgroundResource(R.drawable.bg_btn_outline);
        btnCancel.setTextColor(0xFF1A73E8);
        LinearLayout.LayoutParams lpCancel = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        lpCancel.setMargins(0, 0, 12, 0);
        btnCancel.setLayoutParams(lpCancel);
        btnCancel.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                setResult(RESULT_CANCELED);
                finish();
            }
        });

        Button btnApply = new Button(this);
        btnApply.setText("Áp dụng tùy chọn");
        btnApply.setAllCaps(false);
        btnApply.setBackgroundResource(R.drawable.bg_btn_primary);
        btnApply.setTextColor(0xFFFFFFFF);
        LinearLayout.LayoutParams lpApply = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.4f);
        lpApply.setMargins(12, 0, 0, 0);
        btnApply.setLayoutParams(lpApply);
        btnApply.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (mJobInfo != null && Build.VERSION.SDK_INT >= 24) {
                    PrintJobInfo.Builder builder = new PrintJobInfo.Builder(mJobInfo);
                    builder.putAdvancedOption(OPT_PAGE_FILTER, spPageFilter.getSelectedItemPosition());
                    builder.putAdvancedOption(OPT_REVERSE_ORDER, cbReverse.isChecked() ? 1 : 0);
                    builder.putAdvancedOption(OPT_SCALE_MODE, spScale.getSelectedItemPosition());
                    builder.putAdvancedOption(OPT_DITHER_MODE, spDither.getSelectedItemPosition());
                    builder.putAdvancedOption(OPT_BRIGHTNESS, sbBrightness.getProgress() - 40);
                    builder.putAdvancedOption(OPT_FAST_MODE, cbFastMode.isChecked() ? 1 : 0);

                    Intent result = new Intent();
                    result.putExtra(PrintService.EXTRA_PRINT_JOB_INFO, builder.build());
                    setResult(RESULT_OK, result);
                } else {
                    setResult(RESULT_OK);
                }
                finish();
            }
        });

        btnRow.addView(btnCancel);
        btnRow.addView(btnApply);
        root.addView(btnRow);

        setContentView(scroll);
    }

    private TextView makeLabel(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(0xFF475569);
        tv.setTextSize(13f);
        tv.setPadding(0, 14, 0, 4);
        return tv;
    }
}
