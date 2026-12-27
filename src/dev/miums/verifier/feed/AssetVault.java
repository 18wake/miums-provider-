package dev.miums.verifier.feed;

import android.content.Context;
import android.graphics.BitmapFactory;
import android.util.Log;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.security.MessageDigest;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Content-addressed binary asset cache for MiUMS Feed Protocol v1.
 * Stores deduplicated PNG/WebP/JPEG assets under {@code cacheDir/feed_assets/}
 * and serves them via {@code LiveFeedProvider.openFile()}.
 */
public final class AssetVault implements FeedNormalizer.AssetRegistrar {

    private static final String TAG = "MiUmsVerifier.Feed";
    private static final String DIR_NAME = "feed_assets";
    private static final int MAX_FILES = 64;
    private static final long MAX_TOTAL_BYTES = 8L * 1024L * 1024L;
    private static final int MAX_SINGLE_BYTES = 512 * 1024;
    private static final Pattern HASH_PATTERN = Pattern.compile("^[0-9a-f]{16,64}$");

    private static final class Entry {
        final File file;
        final String mime;
        final long bytes;

        Entry(File file, String mime, long bytes) {
            this.file = file;
            this.mime = mime;
            this.bytes = bytes;
        }
    }

    private final Object mLock = new Object();
    private final File mDir;
    private final LinkedHashMap<String, Entry> mEntries = new LinkedHashMap<>(16, 0.75f, true);
    private long mTotalBytes = 0L;

    public AssetVault(Context ctx) {
        Context app = ctx.getApplicationContext();
        File base = (app != null ? app : ctx).getCacheDir();
        mDir = new File(base, DIR_NAME);
        if (!mDir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            mDir.mkdirs();
        }
        scanExistingLocked();
    }

    @Override
    public FeedEnvelope.AssetRef register(byte[] data, String mime, int width, int height, String sanitizedUrl) {
        if (data == null || data.length == 0 || data.length > MAX_SINGLE_BYTES) {
            return null;
        }
        String hash = sha256Hex16(data);
        if (hash.isEmpty()) {
            return null;
        }
        String resolvedMime = (mime == null || mime.isEmpty() || "application/octet-stream".equals(mime))
                ? FeedNormalizer.sniffImageMime(data)
                : mime;
        int w = width;
        int h = height;
        if (w <= 0 || h <= 0) {
            try {
                BitmapFactory.Options opts = new BitmapFactory.Options();
                opts.inJustDecodeBounds = true;
                BitmapFactory.decodeByteArray(data, 0, data.length, opts);
                if (opts.outWidth > 0 && opts.outHeight > 0) {
                    w = opts.outWidth;
                    h = opts.outHeight;
                }
            } catch (Throwable ignored) {
            }
        }

        synchronized (mLock) {
            File target = new File(mDir, hash + ".bin");
            if (!target.isFile() || target.length() != data.length) {
                File tmp = new File(mDir, hash + ".tmp");
                try (FileOutputStream fos = new FileOutputStream(tmp)) {
                    fos.write(data);
                    fos.flush();
                } catch (Throwable t) {
                    Log.w(TAG, "asset write failed hash=" + hash, t);
                    //noinspection ResultOfMethodCallIgnored
                    tmp.delete();
                    return null;
                }
                if (target.exists()) {
                    //noinspection ResultOfMethodCallIgnored
                    target.delete();
                }
                if (!tmp.renameTo(target)) {
                    try (FileOutputStream fos = new FileOutputStream(target)) {
                        fos.write(data);
                    } catch (Throwable t) {
                        Log.w(TAG, "asset fallback write failed hash=" + hash, t);
                        //noinspection ResultOfMethodCallIgnored
                        tmp.delete();
                        return null;
                    }
                    //noinspection ResultOfMethodCallIgnored
                    tmp.delete();
                }
            }
            Entry prev = mEntries.remove(hash);
            if (prev != null) {
                mTotalBytes -= prev.bytes;
            }
            mEntries.put(hash, new Entry(target, resolvedMime, target.length()));
            mTotalBytes += target.length();
            evictLocked();
        }
        return new FeedEnvelope.AssetRef(
                hash,
                resolvedMime,
                w,
                h,
                data.length,
                FeedProtocolV1.URI_ASSET_PREFIX + hash,
                sanitizedUrl == null ? "" : sanitizedUrl
        );
    }

    public File resolveAssetFile(String hash) {
        if (hash == null || !HASH_PATTERN.matcher(hash).matches()) {
            return null;
        }
        synchronized (mLock) {
            Entry e = mEntries.get(hash);
            if (e != null && e.file.isFile()) {
                return e.file;
            }
            File f = new File(mDir, hash + ".bin");
            if (f.isFile()) {
                String mime = sniffFileMime(f);
                mEntries.put(hash, new Entry(f, mime, f.length()));
                mTotalBytes += f.length();
                return f;
            }
            return null;
        }
    }

    public String resolveMime(String hash) {
        if (hash == null || !HASH_PATTERN.matcher(hash).matches()) {
            return "application/octet-stream";
        }
        synchronized (mLock) {
            Entry e = mEntries.get(hash);
            if (e != null && e.mime != null && !e.mime.isEmpty()) {
                return e.mime;
            }
            File f = new File(mDir, hash + ".bin");
            if (f.isFile()) {
                return sniffFileMime(f);
            }
            return "application/octet-stream";
        }
    }

    public int assetCount() {
        synchronized (mLock) {
            return mEntries.size();
        }
    }

    public void clear() {
        synchronized (mLock) {
            for (Entry e : mEntries.values()) {
                //noinspection ResultOfMethodCallIgnored
                e.file.delete();
            }
            mEntries.clear();
            mTotalBytes = 0L;
            File[] files = mDir.listFiles();
            if (files != null) {
                for (File f : files) {
                    //noinspection ResultOfMethodCallIgnored
                    f.delete();
                }
            }
        }
    }

    private void scanExistingLocked() {
        File[] files = mDir.listFiles();
        if (files == null) {
            return;
        }
        for (File f : files) {
            String name = f.getName();
            if (!name.endsWith(".bin") || !f.isFile()) {
                continue;
            }
            String hash = name.substring(0, name.length() - 4);
            if (!HASH_PATTERN.matcher(hash).matches()) {
                continue;
            }
            long len = f.length();
            if (len <= 0L) {
                //noinspection ResultOfMethodCallIgnored
                f.delete();
                continue;
            }
            mEntries.put(hash, new Entry(f, sniffFileMime(f), len));
            mTotalBytes += len;
        }
        evictLocked();
    }

    private void evictLocked() {
        while (mEntries.size() > MAX_FILES || mTotalBytes > MAX_TOTAL_BYTES) {
            Iterator<Map.Entry<String, Entry>> it = mEntries.entrySet().iterator();
            if (!it.hasNext()) {
                break;
            }
            Entry victim = it.next().getValue();
            it.remove();
            mTotalBytes -= victim.bytes;
            //noinspection ResultOfMethodCallIgnored
            victim.file.delete();
        }
    }

    private static String sniffFileMime(File f) {
        byte[] header = new byte[12];
        try (FileInputStream fis = new FileInputStream(f)) {
            int n = fis.read(header);
            if (n > 0) {
                byte[] slice = n == header.length ? header : java.util.Arrays.copyOf(header, n);
                return FeedNormalizer.sniffImageMime(slice);
            }
        } catch (Throwable ignored) {
        }
        return "application/octet-stream";
    }

    public static String sha256Hex16(byte[] data) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(data);
            StringBuilder sb = new StringBuilder(16);
            for (int i = 0; i < 8; i++) {
                sb.append(String.format(Locale.US, "%02x", digest[i] & 0xFF));
            }
            return sb.toString();
        } catch (Throwable ignored) {
            return "";
        }
    }
}
