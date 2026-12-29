package com.aznixl.videowall;

/** Strip common release tags locally; the user can review the title before any network call. */
final class CoverTitle {
    static String guess(String file){
        String name=file.replaceFirst("(?i)\\.(mkv|mp4|mov|avi|webm|m4v|flv|ts|wmv|m2ts|rmvb|3gp)$","");
        String cleaned=name.replaceFirst("^\\[[^\\]]{1,50}\\]\\s*","")
                .replaceFirst("(?i)[ ._\\[(（-]+(?:(?:19|20)\\d{2}|(?:480|720|1080|1440|2160|4320)[pi]|[48]k|s\\d{1,2}e\\d+|bd|bdrip|bluray|blu-ray|webrip|web-dl|hdr|[xh]26[45]|hevc|dts)(?:\\b|_).*","")
                .replaceAll("[._ ]+"," ").trim();
        return cleaned.isEmpty()?name:cleaned;
    }
}
