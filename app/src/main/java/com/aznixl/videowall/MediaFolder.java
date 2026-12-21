package com.aznixl.videowall;

import java.util.ArrayList;
import java.util.List;

/** 媒体库文件夹及其视频集合。 */
final class MediaFolder {
    final long id;
    final String name;
    final List<MediaItem> items = new ArrayList<>();

    MediaFolder(long id, String name) {
        this.id = id;
        this.name = name;
    }
}
