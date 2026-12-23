package com.example.netchat.util;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.util.Base64;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;

/**
 * 图片压缩：把相册图片缩到合适尺寸，再转成 JPEG Base64，便于走 JSON 消息。
 */
public final class ImageUtils {
    private static final int MAX_DIMENSION = 1280;
    private static final int MAX_BYTES = 380 * 1024;

    private ImageUtils() {
    }

    public static String compressToBase64(Context context, Uri uri) throws IOException {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        try (InputStream in = context.getContentResolver().openInputStream(uri)) {
            BitmapFactory.decodeStream(in, null, bounds);
        }
        int sampleSize = calculateSampleSize(bounds.outWidth, bounds.outHeight);

        BitmapFactory.Options decode = new BitmapFactory.Options();
        decode.inSampleSize = sampleSize;
        Bitmap bitmap;
        try (InputStream in = context.getContentResolver().openInputStream(uri)) {
            bitmap = BitmapFactory.decodeStream(in, null, decode);
        }
        if (bitmap == null) {
            throw new IOException("无法解码图片");
        }

        Bitmap scaled = scaleDown(bitmap, MAX_DIMENSION);
        if (scaled != bitmap) {
            bitmap.recycle();
        }

        ByteArrayOutputStream output = new ByteArrayOutputStream();
        int quality = 72;
        scaled.compress(Bitmap.CompressFormat.JPEG, quality, output);
        byte[] data = output.toByteArray();
        while (data.length > MAX_BYTES && quality > 40) {
            quality -= 10;
            output.reset();
            scaled.compress(Bitmap.CompressFormat.JPEG, quality, output);
            data = output.toByteArray();
        }
        scaled.recycle();
        return Base64.encodeToString(data, Base64.NO_WRAP);
    }

    private static int calculateSampleSize(int width, int height) {
        int sample = 1;
        if (width <= 0 || height <= 0) {
            return sample;
        }
        while (Math.max(width, height) / (sample * 2) >= MAX_DIMENSION) {
            sample *= 2;
        }
        return sample;
    }

    private static Bitmap scaleDown(Bitmap source, int maxDimension) {
        int width = source.getWidth();
        int height = source.getHeight();
        int largest = Math.max(width, height);
        if (largest <= maxDimension) {
            return source;
        }
        float ratio = (float) maxDimension / largest;
        int newWidth = Math.round(width * ratio);
        int newHeight = Math.round(height * ratio);
        return Bitmap.createScaledBitmap(source, newWidth, newHeight, true);
    }
}
