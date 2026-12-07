package gg.vape.mapping;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import javassist.bytecode.ClassFile;

public final class LunarBakedClassCache {
    private static volatile boolean attempted;
    private static volatile ZipFile[] zips = new ZipFile[0];

    private LunarBakedClassCache() {
    }

    public static boolean nameMatches(byte[] bytes, String className) {
        if (bytes == null || className == null) {
            return false;
        }
        try {
            ClassFile classFile = new ClassFile(new DataInputStream(new ByteArrayInputStream(bytes)));
            return className.equals(classFile.getName());
        } catch (Throwable throwable) {
            return false;
        }
    }

    public static synchronized byte[] lookup(String className) {
        if (!attempted) {
            initialize();
        }
        ZipFile[] zipFiles = zips;
        if (zipFiles.length == 0 || className == null) {
            return null;
        }
        for (ZipFile zipFile : zipFiles) {
            try {
                ZipEntry entry = zipFile.getEntry(className);
                if (entry == null) {
                    entry = zipFile.getEntry(className + ".class");
                }
                if (entry == null) {
                    entry = zipFile.getEntry(className.replace('.', '/') + ".class");
                }
                if (entry == null) {
                    continue;
                }
                byte[] bytes = readAll(zipFile.getInputStream(entry));
                if (nameMatches(bytes, className)) {
                    return bytes;
                }
            } catch (Throwable throwable) {
                // try the next cached bake
            }
        }
        return null;
    }

    private static synchronized void initialize() {
        if (attempted) {
            return;
        }
        attempted = true;
        try {
            File cacheDir = new File(System.getProperty("user.home"),
                ".lunarclient" + File.separator + "offline" + File.separator + "multiver" + File.separator + "cache");
            List<File> bakes = new ArrayList<File>();
            collectBakes(cacheDir, 0, bakes);
            if (bakes.isEmpty()) {
                return;
            }
            File[] ordered = bakes.toArray(new File[0]);
            Arrays.sort(ordered, new Comparator<File>() {
                @Override
                public int compare(File left, File right) {
                    long l = left.lastModified();
                    long r = right.lastModified();
                    return l == r ? 0 : (r < l ? -1 : 1);
                }
            });
            List<ZipFile> opened = new ArrayList<ZipFile>();
            for (File bake : ordered) {
                if (opened.size() >= 4) {
                    break;
                }
                try {
                    opened.add(new ZipFile(bake));
                } catch (Throwable throwable) {
                    // skip unusable file
                }
            }
            zips = opened.toArray(new ZipFile[0]);
        } catch (Throwable throwable) {
            zips = new ZipFile[0];
        }
    }

    private static void collectBakes(File directory, int depth, List<File> out) {
        if (directory == null || depth > 2) {
            return;
        }
        File[] children = directory.listFiles();
        if (children == null) {
            return;
        }
        for (File child : children) {
            if (child.isFile() && "bake.zip".equalsIgnoreCase(child.getName())) {
                out.add(child);
            }
        }
        for (File child : children) {
            if (child.isDirectory()) {
                collectBakes(child, depth + 1, out);
            }
        }
    }

    private static byte[] readAll(InputStream inputStream) throws IOException {
        try {
            ByteArrayOutputStream outputStream = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int count;
            while ((count = inputStream.read(buffer)) != -1) {
                outputStream.write(buffer, 0, count);
            }
            return outputStream.toByteArray();
        } finally {
            inputStream.close();
        }
    }
}
