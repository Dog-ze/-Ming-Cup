package com.example.backend.record;

import com.example.backend.entity.UploadFile;

import java.util.Locale;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 受管图片 URL 只用于识别服务端文件名。它不参与删除，也不接受任意路径。
 * 公开格式：/uploads/records/{uuid}.{ext}
 * 私有格式：/api/records/images/{uuid}.{ext}/content
 */
public final class RecordImageUrls {
    private static final String UUID_PATTERN =
            "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}";
    private static final String EXT_PATTERN = "(?:jpg|png|webp)";
    private static final Pattern PUBLIC_URL = Pattern.compile(
            "\\A/uploads/records/(" + UUID_PATTERN + "\\.(" + EXT_PATTERN + "))\\z");
    private static final Pattern PRIVATE_URL = Pattern.compile(
            "\\A/api/records/images/(" + UUID_PATTERN + "\\.(" + EXT_PATTERN + "))/content\\z");
    private static final String STORAGE_NAME =
            "\\A" + UUID_PATTERN + "\\.(?:jpg|png|webp)\\z";

    private RecordImageUrls() {
    }

    /**
     * 返回受管 URL 对应的规范服务端文件名；外链、旧文件名和任何带路径段的输入返回 null。
     * 是否真的存在 upload_file 行由调用者在数据库中核对。
     */
    public static String storageName(String url) {
        if (url == null) return null;
        Matcher publicMatcher = PUBLIC_URL.matcher(url);
        Matcher privateMatcher = PRIVATE_URL.matcher(url);
        Matcher matcher = publicMatcher.matches() ? publicMatcher : privateMatcher;
        if (!matcher.matches()) return null;
        String candidate = matcher.group(1).toLowerCase(Locale.ROOT);
        String uuid = candidate.substring(0, 36);
        try {
            if (!UUID.fromString(uuid).toString().equals(uuid)) return null;
        } catch (IllegalArgumentException ignored) {
            return null;
        }
        String extension = candidate.substring(37);
        if (uuid.length() != 36 || !extension.equals(candidate.substring(candidate.lastIndexOf('.') + 1))) {
            return null;
        }
        return candidate;
    }

    /** 此方法仅用于服务端生成或回读的文件名；不得用于解析客户端 URL 后直接拼接磁盘路径。 */
    public static String validStorageName(String storageName) {
        if (storageName == null || !storageName.matches(STORAGE_NAME)) {
            throw new IllegalArgumentException("非法服务端文件名");
        }
        String uuid = storageName.substring(0, 36);
        if (!UUID.fromString(uuid).toString().equals(uuid)) {
            throw new IllegalArgumentException("非法服务端文件名");
        }
        return storageName;
    }

    public static String uploadUrl(UploadFile file, boolean privateAccess) {
        String storageName = validStorageName(file.getStorageName());
        return privateAccess
                ? "/api/records/images/" + storageName + "/content"
                : "/uploads/records/" + storageName;
    }
}
