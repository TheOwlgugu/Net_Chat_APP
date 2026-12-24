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
 * ===== 图片压缩：相册图 → 小尺寸 JPEG → Base64 文本 =====
 *
 * <p>本项目的图片不走文件传输，而是把图片转成 Base64 字符串塞进一条 WebSocket
 * 文本帧里（{@code Protocol.TYPE_IMAGE} 的 {@code data} 字段）。所以必须先把图压到
 * "足够小"：
 * <ul>
 *   <li>尺寸：最长边 ≤ {@value #MAX_DIMENSION} px，避免大图浪费流量和内存；</li>
 *   <li>体积：JPEG 字节数尽量 ≤ {@code 380 KB}，Base64 后约 500 KB，单帧能接受；</li>
 *   <li>画质：从质量 72 起步，太小就逐级降质量，保证照片仍可辨认。</li>
 * </ul>
 *
 * <p><b>线程要求</b>：整个方法会做两次解码 + 一次缩放 + 多次压缩，耗时可达数十到数百毫秒，
 * <b>绝不能在主线程调用</b>。调用方 {@code ChatActivity.onImagePicked()} 通过
 * {@code ChatManager.runOnIo(...)} 把它丢到单线程池执行。
 *
 * <p><b>内存要点</b>：一张 4000×3000 的图若直接完整解码，占 4000×3000×4 ≈ 48 MB，
 * 很容易触发 OOM。所以这里先"只读图头"拿到宽高，算出降采样比例，再按比例解码。
 */
public final class ImageUtils {

    /** 压缩后最长边的像素上限。1280 足够聊天查看，又能把体积压到几百 KB。 */
    private static final int MAX_DIMENSION = 1280;

    /** 压缩后字节数上限（Base64 编码前的原始 JPEG 字节）。380 KB → Base64 约 507 KB。 */
    private static final int MAX_BYTES = 380 * 1024;

    /** 工具类不需要实例化。 */
    private ImageUtils() {
    }

    /**
     * 把相册里选中的图片压缩并编码成 Base64 字符串（无换行）。
     *
     * <p>整体分三步：
     * <ol>
     *   <li><b>预读尺寸</b>：{@code inJustDecodeBounds = true} 只解析图头，不分配像素内存，
     *       拿到原始宽高后算出 {@code inSampleSize}；</li>
     *   <li><b>降采样解码 + 精确缩放</b>：按 sampleSize 解码（长宽各缩小整数倍），
     *       再等比缩放到最长边 ≤1280，得到最终位图；</li>
     *   <li><b>质量自适应压缩</b>：以质量 72 压一次，超限就每次减 10 重压，
     *       直到体积达标或质量降到 40 以下。</li>
     * </ol>
     *
     * @param context Context，用来通过 ContentResolver 打开图片流
     * @param uri     Photo Picker 返回的图片 Uri（content:// 形式）
     * @return Base64(NO_WRAP) 字符串，可直接放进 JSON
     * @throws IOException 图片无法打开或无法解码时抛出，由调用方转成用户提示
     */
    public static String compressToBase64(Context context, Uri uri) throws IOException {
        // ---------- 第 1 步：只读图头，拿原始宽高 ----------
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;   // 关键：只解析边界，不分配像素
        try (InputStream in = context.getContentResolver().openInputStream(uri)) {
            BitmapFactory.decodeStream(in, null, bounds);
        }
        // try-with-resources 保证流一定关闭；这里必须重开一次流，
        // 因为上面的流已经被读完（BitmapFactory 不会复用已消费的流）。
        int sampleSize = calculateSampleSize(bounds.outWidth, bounds.outHeight);

        // ---------- 第 2 步：按降采样比例真正解码 ----------
        BitmapFactory.Options decode = new BitmapFactory.Options();
        decode.inSampleSize = sampleSize;   // 必须是 2 的幂，见 calculateSampleSize 注释
        Bitmap bitmap;
        try (InputStream in = context.getContentResolver().openInputStream(uri)) {
            bitmap = BitmapFactory.decodeStream(in, null, decode);
        }
        if (bitmap == null) {
            // 文件损坏、格式不支持、或 Uri 权限已失效，都走这里。
            throw new IOException("无法解码图片");
        }

        // ---------- 第 3 步：精确缩放 + 质量压缩 ----------
        Bitmap scaled = scaleDown(bitmap, MAX_DIMENSION);
        if (scaled != bitmap) {
            // createScaledBitmap 返回的是新对象，原图不再需要，立刻回收释放内存。
            bitmap.recycle();
        }

        ByteArrayOutputStream output = new ByteArrayOutputStream();
        int quality = 72;                                   // 起始质量：肉眼基本无损
        scaled.compress(Bitmap.CompressFormat.JPEG, quality, output);
        byte[] data = output.toByteArray();
        // 体积超限且还有下降空间时，每次降 10 点质量重压。
        // 注意循环条件是 quality > 40：降到 42 时仍会再压一次到 32，
        // 所以实际下限是 32（很少触发，通常 72 或 62 就够）。
        while (data.length > MAX_BYTES && quality > 40) {
            quality -= 10;
            output.reset();                                 // 清空上一次压缩的字节
            scaled.compress(Bitmap.CompressFormat.JPEG, quality, output);
            data = output.toByteArray();
        }
        scaled.recycle();                                   // 压缩完立刻回收

        // NO_WRAP：不插入换行符。默认行为（DEFAULT）每 76 字符换行一次，
        // 会让字符串凭空变长，还会让某些解析端出错。
        return Base64.encodeToString(data, Base64.NO_WRAP);
    }

    /**
     * 计算 {@code BitmapFactory.Options.inSampleSize}（降采样倍数）。
     *
     * <p>算法：从 1 开始，只要"再缩小一倍后最长边仍然 ≥1280"就把倍数乘 2。
     * 例如原图 4000×3000：
     * sample=1 → 4000/2=2000 ≥1280，继续；sample=2 → 4000/4=1000 &lt;1280，停止。
     * 最终 sample=2，解码得到 2000×1500，再由 {@link #scaleDown} 精确缩到 1280×960。
     *
     * <p>为什么要用 2 的幂：BitmapFactory 对非 2 的幂的 inSampleSize 只会向下取到最近的
     * 2 的幂，写别的值没有意义。
     *
     * @return 降采样倍数，最小 1（不降采样）
     */
    private static int calculateSampleSize(int width, int height) {
        int sample = 1;
        if (width <= 0 || height <= 0) {
            // 图头解析失败（bounds 未填充）时不做降采样，让后面的解码去报错。
            return sample;
        }
        while (Math.max(width, height) / (sample * 2) >= MAX_DIMENSION) {
            sample *= 2;
        }
        return sample;
    }

    /**
     * 把位图等比缩放到"最长边 = maxDimension"。
     *
     * <p>如果本来就不超过上限，<b>直接返回原对象</b>（不复制）。
     * 调用方必须用 {@code scaled != bitmap} 判断是否发生了缩放，
     * 只有在"确实新建了对象"时才需要 recycle 原图——否则会把正在使用的位图回收掉。
     *
     * @param source       原图
     * @param maxDimension 允许的最长边
     * @return 缩放后的位图（可能是原对象本身）
     */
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
        // 第三个参数 true = 双线性过滤，缩小时噪声更少、观感更好。
        return Bitmap.createScaledBitmap(source, newWidth, newHeight, true);
    }
}
