package io.github.aaron_gh.lindeck;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Reads a squashfs 4.0 image (the NixOS container image of linuxcontainers.org): its tree, file data
 * and owners, with zstd, xz or gzip compression. Hard links come out as separate entries of the same
 * inode; extended attributes are not read.
 */
final class SquashFs implements Closeable {
    static final int DIR = 1, FILE = 2, SYMLINK = 3, BLOCK_DEV = 4, CHAR_DEV = 5, FIFO = 6, SOCKET = 7;

    private static final int METADATA_SIZE = 8192;
    private static final int COMPRESSION_GZIP = 1, COMPRESSION_XZ = 4, COMPRESSION_ZSTD = 6;

    private final RandomAccessFile file;
    private final int blockSize;
    private final long inodeCount;
    private final int compression;
    private final long rootInode;
    private final long inodeTable;
    private final long directoryTable;
    private final long[] ids;
    private final long[][] fragments;
    /** Decompressed metadata blocks by their position, for the inode and directory tables. */
    private final Map<Long, byte[]> metadataCache = new LinkedHashMap<Long, byte[]>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Long, byte[]> e) {
            return size() > 256;
        }
    };

    /** One entry of the tree, given to {@link Visitor#entry} in the order of the directory listing. */
    static final class Entry {
        /** Path in the image, without a leading slash; "" for the root. */
        String path;
        int type;
        /** Permission bits, with set-user-ID, set-group-ID and sticky. */
        int mode;
        long uid;
        long gid;
        long size;
        String linkTarget;
        long mtime;
        // Where a regular file's data is.
        long blocksStart;
        int[] blockSizes;
        long fragment = 0xffffffffL;
        int fragmentOffset;
    }

    interface Visitor {
        /** Called for every entry, parents before children. */
        void entry(Entry e) throws IOException;
    }

    SquashFs(java.io.File image) throws IOException {
        file = new RandomAccessFile(image, "r");
        byte[] sb = new byte[96];
        file.readFully(sb);
        if (u32(sb, 0) != 0x73717368L) throw new IOException("Not a squashfs image");
        if (u16(sb, 28) != 4) throw new IOException("Unsupported squashfs version " + u16(sb, 28));
        inodeCount = u32(sb, 4);
        blockSize = (int) u32(sb, 12);
        long fragmentCount = u32(sb, 16);
        compression = u16(sb, 20);
        if (compression != COMPRESSION_GZIP && compression != COMPRESSION_XZ && compression != COMPRESSION_ZSTD) {
            throw new IOException("Unsupported squashfs compression " + compression);
        }
        int idCount = u16(sb, 26);
        rootInode = u64(sb, 32);
        long idTable = u64(sb, 48);
        inodeTable = u64(sb, 64);
        directoryTable = u64(sb, 72);
        long fragmentTable = u64(sb, 80);

        ids = new long[idCount];
        byte[] idData = readTable(idTable, idCount * 4L);
        for (int i = 0; i < idCount; i++) ids[i] = u32(idData, i * 4);

        fragments = new long[(int) fragmentCount][];
        if (fragmentCount > 0 && fragmentTable != -1L) {
            byte[] f = readTable(fragmentTable, fragmentCount * 16);
            for (int i = 0; i < fragmentCount; i++) {
                fragments[i] = new long[]{u64(f, i * 16), u32(f, i * 16 + 8)};
            }
        }
    }

    @Override
    public void close() throws IOException {
        file.close();
    }

    /** The number of inodes: files, folders and links, each hard-linked file once. */
    long inodeCount() {
        return inodeCount;
    }

    /** Visits the whole tree, depth first. */
    void walk(Visitor v) throws IOException {
        walk(rootInode, "", v);
    }

    private void walk(long inodeRef, String path, Visitor v) throws IOException {
        MetadataReader in = new MetadataReader(inodeTable, inodeRef);
        Entry e = new Entry();
        e.path = path;
        int type = in.u16();
        e.mode = in.u16() & 07777;
        e.uid = ids[in.u16()];
        e.gid = ids[in.u16()];
        e.mtime = in.u32();
        in.u32(); // inode number
        long dirBlock = 0;
        int dirOffset = 0;
        long dirSize = 0;
        switch (type) {
            case 1: // directory
                dirBlock = in.u32();
                in.u32(); // link count
                dirSize = in.u16();
                dirOffset = in.u16();
                in.u32(); // parent
                e.type = DIR;
                break;
            case 8: // extended directory
                in.u32(); // link count
                dirSize = in.u32();
                dirBlock = in.u32();
                in.u32(); // parent
                in.u16(); // index count
                dirOffset = in.u16();
                in.u32(); // xattr
                e.type = DIR;
                break;
            case 2: // file
                e.blocksStart = in.u32();
                e.fragment = in.u32();
                e.fragmentOffset = (int) in.u32();
                e.size = in.u32();
                readBlockList(in, e);
                e.type = FILE;
                break;
            case 9: // extended file
                e.blocksStart = in.u64();
                e.size = in.u64();
                in.u64(); // sparse bytes
                in.u32(); // link count
                e.fragment = in.u32();
                e.fragmentOffset = (int) in.u32();
                in.u32(); // xattr
                readBlockList(in, e);
                e.type = FILE;
                break;
            case 3: // symlink
            case 10: { // extended symlink
                in.u32(); // link count
                int n = (int) in.u32();
                e.linkTarget = new String(in.bytes(n), StandardCharsets.UTF_8);
                e.type = SYMLINK;
                break;
            }
            case 4: case 11: e.type = BLOCK_DEV; break;
            case 5: case 12: e.type = CHAR_DEV; break;
            case 6: case 13: e.type = FIFO; break;
            case 7: case 14: e.type = SOCKET; break;
            default: throw new IOException("Unknown inode type " + type + " at " + path);
        }
        v.entry(e);
        if (e.type != DIR) return;
        // The listing's size counts 3 bytes more than it has (for "." and "..").
        long remaining = dirSize - 3;
        if (remaining <= 0) return;
        MetadataReader dir = new MetadataReader(directoryTable, (dirBlock << 16) | dirOffset);
        long read = 0;
        java.util.List<Object[]> children = new java.util.ArrayList<>();
        while (read < remaining) {
            long count = dir.u32() + 1;
            long start = dir.u32();
            dir.u32(); // inode number base
            read += 12;
            for (long i = 0; i < count; i++) {
                int offset = dir.u16();
                dir.u16(); // inode number difference
                dir.u16(); // type
                int nameSize = dir.u16() + 1;
                String name = new String(dir.bytes(nameSize), StandardCharsets.UTF_8);
                read += 8 + nameSize;
                if (name.equals(".") || name.equals("..") || name.contains("/")) {
                    throw new IOException("Bad name in squashfs directory " + path + ": " + name);
                }
                children.add(new Object[]{(start << 16) | offset, name});
            }
        }
        for (Object[] c : children) {
            walk((Long) c[0], path.isEmpty() ? (String) c[1] : path + "/" + c[1], v);
        }
    }

    private void readBlockList(MetadataReader in, Entry e) throws IOException {
        long full = e.size / blockSize;
        long count = e.fragment == 0xffffffffL ? (e.size + blockSize - 1) / blockSize : full;
        e.blockSizes = new int[(int) count];
        for (int i = 0; i < count; i++) e.blockSizes[i] = (int) in.u32();
    }

    /** Writes a regular file's data. */
    void copy(Entry e, OutputStream out) throws IOException {
        long pos = e.blocksStart;
        long left = e.size;
        byte[] buf = new byte[blockSize];
        for (int word : e.blockSizes) {
            int n = (int) Math.min(left, blockSize);
            int stored = word & 0xffffff;
            if (stored == 0) {
                // A sparse block: zeros.
                java.util.Arrays.fill(buf, 0, n, (byte) 0);
                out.write(buf, 0, n);
            } else {
                byte[] raw = read(pos, stored);
                pos += stored;
                if ((word & 0x1000000) != 0) {
                    out.write(raw, 0, n);
                } else {
                    int got = decompress(raw, buf);
                    if (got < n) throw new IOException("Short data block in " + e.path);
                    out.write(buf, 0, n);
                }
            }
            left -= n;
        }
        if (left > 0) {
            if (e.fragment == 0xffffffffL || e.fragment >= fragments.length) {
                throw new IOException("Missing fragment of " + e.path);
            }
            byte[] block = fragment((int) e.fragment);
            if (e.fragmentOffset + left > block.length) throw new IOException("Short fragment for " + e.path);
            out.write(block, e.fragmentOffset, (int) left);
        }
    }

    private int lastFragment = -1;
    private byte[] lastFragmentData;

    private byte[] fragment(int index) throws IOException {
        if (index == lastFragment) return lastFragmentData;
        long start = fragments[index][0];
        int word = (int) fragments[index][1];
        int stored = word & 0xffffff;
        byte[] raw = read(start, stored);
        byte[] data;
        if ((word & 0x1000000) != 0) {
            data = raw;
        } else {
            byte[] buf = new byte[blockSize];
            int n = decompress(raw, buf);
            data = java.util.Arrays.copyOf(buf, n);
        }
        lastFragment = index;
        lastFragmentData = data;
        return data;
    }

    /** A table stored as metadata blocks, with a list of the blocks' positions at [lookup]. */
    private byte[] readTable(long lookup, long size) throws IOException {
        int blocks = (int) ((size + METADATA_SIZE - 1) / METADATA_SIZE);
        byte[] index = read(lookup, blocks * 8);
        ByteArrayOutputStream out = new ByteArrayOutputStream((int) size);
        for (int i = 0; i < blocks; i++) out.write(metadataBlock(u64(index, i * 8)).data);
        byte[] all = out.toByteArray();
        if (all.length < size) throw new IOException("Short squashfs table");
        return all;
    }

    private static final class Block {
        final byte[] data;
        /** Bytes the block takes in the image, with its header. */
        final int stored;

        Block(byte[] data, int stored) {
            this.data = data;
            this.stored = stored;
        }
    }

    private Block metadataBlock(long pos) throws IOException {
        byte[] h = read(pos, 2);
        int header = u16(h, 0);
        int size = header & 0x7fff;
        byte[] raw = read(pos + 2, size);
        if ((header & 0x8000) != 0) return new Block(raw, size + 2);
        byte[] buf = new byte[METADATA_SIZE];
        int n = decompress(raw, buf);
        return new Block(java.util.Arrays.copyOf(buf, n), size + 2);
    }

    /** Reads metadata (inodes, directory listings) across blocks from a reference: block << 16 | offset. */
    private final class MetadataReader {
        private final long table;
        private long block;
        private byte[] data;
        private int pos;
        private long next;

        MetadataReader(long table, long ref) throws IOException {
            this.table = table;
            load(ref >>> 16);
            pos = (int) (ref & 0xffff);
        }

        private void load(long offset) throws IOException {
            block = offset;
            Long key = table + offset;
            byte[] cached = metadataCache.get(key);
            if (cached != null) {
                data = cached;
                next = offset + nextOffsets.get(key);
            } else {
                Block b = metadataBlock(table + offset);
                data = b.data;
                metadataCache.put(key, data);
                nextOffsets.put(key, b.stored);
                next = offset + b.stored;
            }
            pos = 0;
        }

        byte[] bytes(int n) throws IOException {
            byte[] out = new byte[n];
            int done = 0;
            while (done < n) {
                if (pos >= data.length) load(next);
                int k = Math.min(n - done, data.length - pos);
                System.arraycopy(data, pos, out, done, k);
                pos += k;
                done += k;
            }
            return out;
        }

        int u16() throws IOException {
            return SquashFs.u16(bytes(2), 0);
        }

        long u32() throws IOException {
            return SquashFs.u32(bytes(4), 0);
        }

        long u64() throws IOException {
            return SquashFs.u64(bytes(8), 0);
        }
    }

    /** Stored size of each cached metadata block, to find the block after it. */
    private final Map<Long, Integer> nextOffsets = new java.util.HashMap<>();

    private byte[] read(long pos, int n) throws IOException {
        byte[] b = new byte[n];
        file.seek(pos);
        file.readFully(b);
        return b;
    }

    /** Decompresses [src] into [dst]; returns the number of bytes. */
    private int decompress(byte[] src, byte[] dst) throws IOException {
        switch (compression) {
            case COMPRESSION_ZSTD: {
                long n = com.github.luben.zstd.Zstd.decompressByteArray(dst, 0, dst.length, src, 0, src.length);
                if (com.github.luben.zstd.Zstd.isError(n)) {
                    throw new IOException("zstd: " + com.github.luben.zstd.Zstd.getErrorName(n));
                }
                return (int) n;
            }
            case COMPRESSION_XZ:
                return readAll(new org.tukaani.xz.XZInputStream(new ByteArrayInputStream(src)), dst);
            default:
                return readAll(new java.util.zip.InflaterInputStream(new ByteArrayInputStream(src)), dst);
        }
    }

    private static int readAll(InputStream in, byte[] dst) throws IOException {
        int done = 0;
        int n;
        while (done < dst.length && (n = in.read(dst, done, dst.length - done)) > 0) done += n;
        return done;
    }

    private static int u16(byte[] b, int i) {
        return (b[i] & 0xff) | (b[i + 1] & 0xff) << 8;
    }

    private static long u32(byte[] b, int i) {
        return (b[i] & 0xffL) | (b[i + 1] & 0xffL) << 8 | (b[i + 2] & 0xffL) << 16 | (b[i + 3] & 0xffL) << 24;
    }

    private static long u64(byte[] b, int i) {
        return u32(b, i) | u32(b, i + 4) << 32;
    }
}
