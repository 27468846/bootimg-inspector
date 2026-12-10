package io.github.bootimginspector;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;

public class UriSource implements BootParser.Source {

    private final Context ctx;
    private final Uri uri;

    public UriSource(Context ctx, Uri uri) {
        this.ctx = ctx;
        this.uri = uri;
    }

    @Override
    public long size() {
        long size = 0;
        try (Cursor c = ctx.getContentResolver().query(uri, null, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int i = c.getColumnIndex(OpenableColumns.SIZE);
                if (i >= 0 && !c.isNull(i)) size = c.getLong(i);
            }
        } catch (Throwable ignored) {
        }
        if (size <= 0) {
            try (android.content.res.AssetFileDescriptor afd = ctx.getContentResolver().openAssetFileDescriptor(uri, "r")) {
                if (afd != null) size = afd.getLength();
            } catch (Throwable ignored) {
            }
        }
        return size;
    }

    @Override
    public String name() {
        try (Cursor c = ctx.getContentResolver().query(uri, null, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (i >= 0 && !c.isNull(i)) return c.getString(i);
            }
        } catch (Throwable ignored) {
        }
        String p = uri.getLastPathSegment();
        return p == null ? uri.toString() : p;
    }

    @Override
    public InputStream open(long offset, long length) throws IOException {
        ContentResolver cr = ctx.getContentResolver();
        InputStream in = cr.openInputStream(uri);
        if (in == null) throw new FileNotFoundException(uri.toString());
        if (offset > 0) BootParser.skipFully(in, offset);
        return in;
    }
}