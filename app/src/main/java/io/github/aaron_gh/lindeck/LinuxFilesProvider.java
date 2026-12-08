package io.github.aaron_gh.lindeck;

import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import android.provider.DocumentsContract.Root;
import android.provider.DocumentsProvider;
import android.webkit.MimeTypeMap;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.List;
import java.util.Locale;

/**
 * The home folder of each installed distribution (/home/user) in Android's file manager and file
 * pickers. Document IDs are "distribution:path", the path relative to /home/user. Symbolic links are
 * followed as Linux follows them inside the distribution: absolute targets start at its root.
 */
public class LinuxFilesProvider extends DocumentsProvider {
    private static final String HOME = "home/user";
    private static final int MAX_LINKS = 40;
    private static final int MAX_SEARCH_RESULTS = 200;

    private static final String[] ROOT_COLUMNS = {Root.COLUMN_ROOT_ID, Root.COLUMN_FLAGS, Root.COLUMN_TITLE,
            Root.COLUMN_SUMMARY, Root.COLUMN_DOCUMENT_ID, Root.COLUMN_ICON, Root.COLUMN_AVAILABLE_BYTES};
    private static final String[] DOCUMENT_COLUMNS = {Document.COLUMN_DOCUMENT_ID, Document.COLUMN_MIME_TYPE,
            Document.COLUMN_DISPLAY_NAME, Document.COLUMN_LAST_MODIFIED, Document.COLUMN_FLAGS, Document.COLUMN_SIZE};

    static String authority(Context c) {
        return c.getPackageName() + ".documents";
    }

    /** Android's file manager shows the roots again, after a distribution is installed or removed. */
    static void notifyRootsChanged(Context c) {
        c.getContentResolver().notifyChange(DocumentsContract.buildRootsUri(authority(c)), null);
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    private File files() {
        return getContext().getFilesDir();
    }

    private static boolean installed(File rootfs) {
        return new File(rootfs, ".lindeck-installed").isFile() && new File(rootfs, HOME).isDirectory();
    }

    @Override
    public Cursor queryRoots(String[] projection) {
        MatrixCursor c = new MatrixCursor(projection != null ? projection : ROOT_COLUMNS);
        Context ctx = getContext();
        for (Installation d : Installation.values()) {
            File rootfs = new File(files(), d.dir);
            if (!installed(rootfs)) continue;
            MatrixCursor.RowBuilder row = c.newRow();
            row.add(Root.COLUMN_ROOT_ID, d.id);
            row.add(Root.COLUMN_FLAGS, Root.FLAG_SUPPORTS_CREATE | Root.FLAG_SUPPORTS_IS_CHILD
                    | Root.FLAG_SUPPORTS_SEARCH | Root.FLAG_LOCAL_ONLY);
            row.add(Root.COLUMN_TITLE, ctx.getString(R.string.app_name));
            row.add(Root.COLUMN_SUMMARY, ctx.getString(R.string.linux_files_root_summary, d.label));
            row.add(Root.COLUMN_DOCUMENT_ID, d.id + ":");
            row.add(Root.COLUMN_ICON, R.mipmap.ic_launcher);
            row.add(Root.COLUMN_AVAILABLE_BYTES, files().getUsableSpace());
        }
        c.setNotificationUri(ctx.getContentResolver(), DocumentsContract.buildRootsUri(authority(ctx)));
        return c;
    }

    /** A document ID split into its distribution's root file system and its path below /home/user. */
    private final class Id {
        final String distribution;
        final File rootfs;
        /** Relative to /home/user, without leading or trailing "/"; empty for the home folder. */
        final String path;

        Id(String documentId) throws FileNotFoundException {
            int colon = documentId.indexOf(':');
            if (colon < 0) throw new FileNotFoundException(documentId);
            distribution = documentId.substring(0, colon);
            Installation d = Installation.of(distribution);
            if (!d.id.equals(distribution)) throw new FileNotFoundException(documentId);
            rootfs = new File(files(), d.dir);
            path = documentId.substring(colon + 1);
            for (String part : path.split("/", -1)) {
                if (path.isEmpty()) break;
                if (part.isEmpty() || part.equals(".") || part.equals("..")) throw new FileNotFoundException(documentId);
            }
        }

        String guestPath() {
            return path.isEmpty() ? "/" + HOME : "/" + HOME + "/" + path;
        }

        String child(String name) {
            return distribution + ":" + (path.isEmpty() ? name : path + "/" + name);
        }

        String parent() {
            int slash = path.lastIndexOf('/');
            return distribution + ":" + (slash < 0 ? "" : path.substring(0, slash));
        }

        String name() {
            return path.substring(path.lastIndexOf('/') + 1);
        }

        /** The file the path leads to, with every link followed. */
        File target() throws FileNotFoundException {
            return resolve(rootfs, guestPath(), true);
        }

        /** The entry itself: a link is not followed. */
        File entry() throws FileNotFoundException {
            return resolve(rootfs, guestPath(), false);
        }
    }

    /**
     * The host file of a path in a distribution, resolving links as the kernel would inside it.
     * [followLast]: also follow a link in the last component.
     */
    static File resolve(File rootfs, String guestPath, boolean followLast) throws FileNotFoundException {
        String root = rootfs.getAbsolutePath();
        Deque<String> todo = new ArrayDeque<>(Arrays.asList(guestPath.split("/")));
        List<String> done = new ArrayList<>();
        int links = 0;
        while (!todo.isEmpty()) {
            String part = todo.pollFirst();
            if (part.isEmpty() || part.equals(".")) continue;
            if (part.equals("..")) {
                if (!done.isEmpty()) done.remove(done.size() - 1);
                continue;
            }
            done.add(part);
            if (todo.isEmpty() && !followLast) break;
            java.nio.file.Path p = new File(rootfs, String.join("/", done)).toPath();
            if (!Files.isSymbolicLink(p)) continue;
            if (++links > MAX_LINKS) throw new FileNotFoundException(guestPath + ": too many links");
            String link;
            try {
                link = Files.readSymbolicLink(p).toString();
            } catch (IOException e) {
                throw new FileNotFoundException(guestPath);
            }
            done.remove(done.size() - 1);
            // proot's --link2symlink makes links with host paths into the root file system.
            if (link.startsWith(root + "/")) link = link.substring(root.length());
            if (link.startsWith("/")) done.clear();
            List<String> parts = Arrays.asList(link.split("/"));
            for (int i = parts.size() - 1; i >= 0; i--) todo.addFirst(parts.get(i));
        }
        return new File(rootfs, String.join("/", done));
    }

    /** proot's --link2symlink keeps hard-linked files under these names. */
    private static boolean hidden(String name) {
        return name.startsWith(".l2s.") || name.startsWith(".proot-");
    }

    private static String mimeType(File f) {
        if (f.isDirectory()) return Document.MIME_TYPE_DIR;
        String name = f.getName();
        int dot = name.lastIndexOf('.');
        if (dot >= 0) {
            String type = MimeTypeMap.getSingleton().getMimeTypeFromExtension(
                    name.substring(dot + 1).toLowerCase(Locale.ROOT));
            if (type != null) return type;
        }
        return "application/octet-stream";
    }

    private void addRow(MatrixCursor c, String documentId, String name) throws FileNotFoundException {
        File f = new Id(documentId).target();
        boolean dir = f.isDirectory();
        int flags = 0;
        if (dir && f.canWrite()) flags |= Document.FLAG_DIR_SUPPORTS_CREATE;
        if (!dir && f.canWrite()) flags |= Document.FLAG_SUPPORTS_WRITE;
        if (!documentId.endsWith(":")) {
            flags |= Document.FLAG_SUPPORTS_DELETE | Document.FLAG_SUPPORTS_RENAME | Document.FLAG_SUPPORTS_MOVE;
        }
        MatrixCursor.RowBuilder row = c.newRow();
        row.add(Document.COLUMN_DOCUMENT_ID, documentId);
        row.add(Document.COLUMN_DISPLAY_NAME, name);
        row.add(Document.COLUMN_MIME_TYPE, mimeType(f));
        row.add(Document.COLUMN_LAST_MODIFIED, f.lastModified());
        row.add(Document.COLUMN_FLAGS, flags);
        row.add(Document.COLUMN_SIZE, dir ? null : f.length());
    }

    @Override
    public Cursor queryDocument(String documentId, String[] projection) throws FileNotFoundException {
        Id id = new Id(documentId);
        if (!id.target().exists()) throw new FileNotFoundException(documentId);
        MatrixCursor c = new MatrixCursor(projection != null ? projection : DOCUMENT_COLUMNS);
        String name = id.path.isEmpty()
                ? getContext().getString(R.string.linux_files_home, Installation.of(id.distribution).label) : id.name();
        addRow(c, documentId, name);
        return c;
    }

    @Override
    public Cursor queryChildDocuments(String parentDocumentId, String[] projection, String sortOrder)
            throws FileNotFoundException {
        Id id = new Id(parentDocumentId);
        File dir = id.target();
        String[] names = dir.list();
        if (names == null) throw new FileNotFoundException(parentDocumentId);
        MatrixCursor c = new MatrixCursor(projection != null ? projection : DOCUMENT_COLUMNS);
        for (String name : names) {
            if (hidden(name)) continue;
            try {
                addRow(c, id.child(name), name);
            } catch (FileNotFoundException ignored) {
                // A link that leads nowhere.
            }
        }
        c.setNotificationUri(getContext().getContentResolver(),
                DocumentsContract.buildChildDocumentsUri(authority(getContext()), parentDocumentId));
        return c;
    }

    @Override
    public Cursor querySearchDocuments(String rootId, String query, String[] projection) throws FileNotFoundException {
        new Id(rootId + ":"); // Checks the root.
        MatrixCursor c = new MatrixCursor(projection != null ? projection : DOCUMENT_COLUMNS);
        String q = query.toLowerCase(Locale.ROOT);
        Deque<String> dirs = new ArrayDeque<>();
        dirs.add(rootId + ":");
        while (!dirs.isEmpty() && c.getCount() < MAX_SEARCH_RESULTS) {
            Id dirId = new Id(dirs.pollFirst());
            File dir = dirId.entry();
            if (Files.isSymbolicLink(dir.toPath())) continue;
            String[] names = dir.list();
            if (names == null) continue;
            for (String name : names) {
                if (hidden(name)) continue;
                String childId = dirId.child(name);
                File child = new File(dir, name);
                if (name.toLowerCase(Locale.ROOT).contains(q)) {
                    try {
                        addRow(c, childId, name);
                    } catch (FileNotFoundException ignored) {
                    }
                }
                if (child.isDirectory() && !Files.isSymbolicLink(child.toPath()) && !name.startsWith(".")) {
                    dirs.add(childId);
                }
            }
        }
        return c;
    }

    @Override
    public boolean isChildDocument(String parentDocumentId, String documentId) {
        try {
            Id parent = new Id(parentDocumentId);
            Id child = new Id(documentId);
            if (!parent.distribution.equals(child.distribution) || child.path.equals(parent.path)) return false;
            return parent.path.isEmpty() || child.path.startsWith(parent.path + "/");
        } catch (FileNotFoundException e) {
            return false;
        }
    }

    @Override
    public String getDocumentType(String documentId) throws FileNotFoundException {
        return mimeType(new Id(documentId).target());
    }

    @Override
    public ParcelFileDescriptor openDocument(String documentId, String mode, CancellationSignal signal)
            throws FileNotFoundException {
        File f = new Id(documentId).target();
        if (f.isDirectory()) throw new FileNotFoundException(documentId + " is a folder");
        int m = ParcelFileDescriptor.parseMode(mode);
        boolean created = !f.exists();
        ParcelFileDescriptor fd = ParcelFileDescriptor.open(f, m);
        // As createDocument makes files: rw------- rather than rwx------.
        if (created) f.setExecutable(false, false);
        if ((m & ParcelFileDescriptor.MODE_WRITE_ONLY) != 0 || (m & ParcelFileDescriptor.MODE_READ_WRITE) != 0) {
            notifyChildren(new Id(documentId).parent());
        }
        return fd;
    }

    @Override
    public String createDocument(String parentDocumentId, String mimeType, String displayName)
            throws FileNotFoundException {
        Id parent = new Id(parentDocumentId);
        File dir = parent.target();
        String name = freeName(dir, sanitize(displayName), mimeType);
        File f = new File(dir, name);
        boolean made;
        try {
            made = Document.MIME_TYPE_DIR.equals(mimeType) ? f.mkdir() : f.createNewFile();
        } catch (IOException e) {
            made = false;
        }
        if (!made) throw new FileNotFoundException("Can't create " + f);
        if (Installation.of(parent.distribution).sandboxed()) {
            // In the gVisor sandbox a file without an owner attribute belongs to root: give it to the user.
            try {
                android.system.Os.setxattr(f.getAbsolutePath(), RootfsInstaller.OWNER_XATTR,
                        (android.os.Process.myUid() + ":" + android.system.Os.getgid())
                                .getBytes(java.nio.charset.StandardCharsets.UTF_8), 0);
            } catch (android.system.ErrnoException e) {
                Log.line("Owner of " + f + ": " + e.getMessage());
            }
        }
        notifyChildren(parentDocumentId);
        return parent.child(name);
    }

    @Override
    public String renameDocument(String documentId, String displayName) throws FileNotFoundException {
        Id id = new Id(documentId);
        File from = id.entry();
        String name = sanitize(displayName);
        if (name.equals(id.name())) return null;
        File to = new File(from.getParentFile(), name);
        if (to.exists() || !from.renameTo(to)) throw new FileNotFoundException("Can't rename " + from + " to " + name);
        String newId = new Id(id.parent()).child(name);
        revokeDocumentPermission(documentId);
        notifyChildren(id.parent());
        return newId;
    }

    @Override
    public void deleteDocument(String documentId) throws FileNotFoundException {
        Id id = new Id(documentId);
        if (id.path.isEmpty()) throw new FileNotFoundException("The home folder can't be deleted");
        File f = id.entry();
        RootfsInstaller.deleteTree(f);
        if (Files.exists(f.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            throw new FileNotFoundException("Can't delete " + f);
        }
        revokeDocumentPermission(documentId);
        notifyChildren(id.parent());
    }

    @Override
    public void removeDocument(String documentId, String parentDocumentId) throws FileNotFoundException {
        deleteDocument(documentId);
    }

    @Override
    public String moveDocument(String sourceDocumentId, String sourceParentDocumentId, String targetParentDocumentId)
            throws FileNotFoundException {
        Id source = new Id(sourceDocumentId);
        Id target = new Id(targetParentDocumentId);
        if (!source.distribution.equals(target.distribution)) {
            throw new FileNotFoundException("Can't move between distributions");
        }
        File from = source.entry();
        File to = new File(target.target(), source.name());
        if (to.exists() || !from.renameTo(to)) throw new FileNotFoundException("Can't move " + from + " to " + to);
        revokeDocumentPermission(sourceDocumentId);
        notifyChildren(source.parent());
        notifyChildren(targetParentDocumentId);
        return target.child(source.name());
    }

    private void notifyChildren(String parentDocumentId) {
        Context c = getContext();
        c.getContentResolver().notifyChange(DocumentsContract.buildChildDocumentsUri(authority(c), parentDocumentId), null);
    }

    private static String sanitize(String name) throws FileNotFoundException {
        String n = name == null ? "" : name.replace('/', '_').replace('\0', '_').trim();
        if (n.isEmpty() || n.equals(".") || n.equals("..")) throw new FileNotFoundException("Invalid name: " + name);
        return n;
    }

    /** [name], or "name (2).ext" and so on when it is taken. Adds the type's extension to a file without one. */
    private static String freeName(File dir, String name, String mimeType) {
        if (!Document.MIME_TYPE_DIR.equals(mimeType) && name.indexOf('.') <= 0) {
            String ext = MimeTypeMap.getSingleton().getExtensionFromMimeType(mimeType);
            if (ext != null) name = name + "." + ext;
        }
        if (!new File(dir, name).exists()) return name;
        int dot = Document.MIME_TYPE_DIR.equals(mimeType) ? -1 : name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name;
        String ext = dot > 0 ? name.substring(dot) : "";
        for (int i = 2; ; i++) {
            String n = base + " (" + i + ")" + ext;
            if (!new File(dir, n).exists()) return n;
        }
    }
}
