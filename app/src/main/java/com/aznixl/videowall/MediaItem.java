package com.aznixl.videowall;

import android.content.ContentUris;
import android.net.Uri;
import android.provider.MediaStore;

/** 媒体库视频及起播前探测结果。 */
final class MediaItem {
    final long id;
    final String name;
    final String size;
    /** 原始字节数。`size` 是给人看的格式化串，排序得用这个。 */
    long sizeBytes;
    final long durationMs;
    final long dateAdded;
    final long bucketId;
    final String bucketName;
    /**
     * 所在目录的相对路径（形如 `DCIM/Camera`，无前后斜杠）。树形目录模式用。
     * 拿不到就是空串 —— 那种视频在树里归到「未分类」下。
     */
    String relDir = "";

    /** 起播前探测出的显示分辨率（已按旋转角修正）；未知为 0。 */
    int videoW;
    int videoH;
    /** 起播前探测出的编码与平台会选用的解码器。 */
    String videoMime = "";
    String videoDecoder = "";
    int videoDecoderMax;

    MediaItem(long id, String name, String size, long durationMs, long dateAdded,
         long bucketId, String bucketName) {
        this.id = id;
        this.name = name;
        this.size = size;
        this.durationMs = durationMs;
        this.dateAdded = dateAdded;
        this.bucketId = bucketId;
        this.bucketName = bucketName;
    }

    /** 链式补一个原始字节数（构造参数已经够多了，不想再加一个）。 */
    MediaItem withSize(long bytes) {
        this.sizeBytes = bytes;
        return this;
    }

    /** 稳定来源键，不使用临时播放地址；原本地收藏和进度键保持兼容。 */
    String sourceKey() { return "local:" + id; }

    Uri uri() {
        return ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id);
    }
}
