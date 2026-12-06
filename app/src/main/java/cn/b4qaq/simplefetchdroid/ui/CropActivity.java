package cn.b4qaq.simplefetchdroid.ui;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Bundle;
import android.util.Log;
import android.view.View;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;

import cn.b4qaq.simplefetchdroid.R;

/**
 * 背景图裁剪页：在文件管理器选完图片后进入，用户拖动/缩放选框决定背景的显示区域，
 * 可锁定屏幕比例；确认后裁剪、缩放（长边 ≤1280）并保存到应用私有目录作为背景。
 */
public class CropActivity extends BaseActivity {

    public static final String EXTRA_PATH = "path";
    private static final String TAG = "SFD.Theme";

    /** 裁剪源图长边上限（px），兼顾裁剪精度与内存。 */
    private static final int SRC_MAX = 1600;
    /** 保存为背景时的长边上限（px）。 */
    private static final int OUT_MAX = 1280;

    private Bitmap src;
    private CropView cropView;
    private boolean lockRatio = true;
    private float screenRatio = 9f / 19.5f;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_crop);

        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        screenRatio = dm.widthPixels / (float) dm.heightPixels;

        cropView = findViewById(R.id.crop_view);
        View ratioBtn = findViewById(R.id.btn_crop_ratio);
        ratioBtn.setOnClickListener(v -> {
            lockRatio = !lockRatio;
            ((TextView) ratioBtn).setText(lockRatio
                    ? R.string.crop_ratio_screen : R.string.crop_ratio_free);
            cropView.setRatio(lockRatio ? screenRatio : 0f);
        });
        findViewById(R.id.btn_crop_cancel).setOnClickListener(v -> finish());
        findViewById(R.id.btn_crop_confirm).setOnClickListener(v -> confirm());

        Uri uri = getIntent().getData();
        src = decodeUri(uri, SRC_MAX);
        if (src == null) {
            Log.w(TAG, "crop: decode failed for " + uri);
            Toast.makeText(this, R.string.crop_failed, Toast.LENGTH_SHORT).show();
            finish();
            return;
        }
        cropView.post(() -> cropView.setBitmap(src, lockRatio ? screenRatio : 0f));
    }

    /** 裁剪选区并保存为背景文件，结果路径回传给设置页。 */
    private void confirm() {
        Bitmap out = cropView.getCropBitmap();
        if (out == null) {
            Toast.makeText(this, R.string.crop_failed, Toast.LENGTH_SHORT).show();
            return;
        }
        // 长边压到 OUT_MAX 以内，控制背景生成开销
        long lo = Math.max(out.getWidth(), out.getHeight());
        if (lo > OUT_MAX) {
            float s = OUT_MAX / (float) lo;
            Bitmap scaled = Bitmap.createScaledBitmap(out,
                    Math.max(1, Math.round(out.getWidth() * s)),
                    Math.max(1, Math.round(out.getHeight() * s)), true);
            if (scaled != out) out = scaled;
        }
        FileOutputStream fos = null;
        try {
            File f = new File(getFilesDir(), "theme_bg.jpg");
            fos = new FileOutputStream(f);
            boolean ok = out.compress(Bitmap.CompressFormat.JPEG, 85, fos);
            fos.close();
            fos = null;
            Log.i(TAG, "crop: saved " + f.getAbsolutePath() + " ok=" + ok
                    + " len=" + f.length() + " " + out.getWidth() + "x" + out.getHeight());
            if (!ok || f.length() <= 0) throw new IllegalStateException("compress failed");
            Intent data = new Intent();
            data.putExtra(EXTRA_PATH, f.getAbsolutePath());
            setResult(RESULT_OK, data);
            finish();
        } catch (Throwable t) {
            Log.w(TAG, "crop: save failed", t);
            Toast.makeText(this, R.string.crop_failed, Toast.LENGTH_SHORT).show();
        } finally {
            try { if (fos != null) fos.close(); } catch (Throwable ignore) {}
        }
    }

    /** 解码所选图片，按 maxDim 长边降采样；失败返回 null。 */
    private Bitmap decodeUri(Uri uri, int maxDim) {
        if (uri == null) return null;
        InputStream is = null;
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            is = getContentResolver().openInputStream(uri);
            if (is == null) return null;
            BitmapFactory.decodeStream(is, null, bounds);
            is.close();
            is = null;
            int ow = bounds.outWidth, oh = bounds.outHeight;
            if (ow <= 0 || oh <= 0) return null;
            int inSample = 1;
            while (Math.max(ow, oh) / (inSample * 2) > maxDim) inSample *= 2;

            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = inSample;
            opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
            is = getContentResolver().openInputStream(uri);
            if (is == null) return null;
            return BitmapFactory.decodeStream(is, null, opts);
        } catch (Throwable t) {
            Log.w(TAG, "crop: decodeUri failed", t);
            return null;
        } finally {
            try { if (is != null) is.close(); } catch (Throwable ignore) {}
        }
    }
}
