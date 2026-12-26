package com.winlator.container;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import com.winlator.core.FileUtils;
import com.winlator.core.ImageUtils;
import com.winlator.core.StringUtils;
import com.winlator.core.WineUtils;
import com.winlator.win32.MSLink;
import com.winlator.xenvironment.RootFS;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.nio.BufferUnderflowException;
import java.util.Iterator;
import java.util.Locale;
import java.util.UUID;

public class Shortcut {
    public enum CreateResult {CREATED, ALREADY_EXISTS, FAILED}

    private static final short[] ICON_SIZES = {256, 128, 96, 80, 72, 64, 48, 40, 32, 24, 20, 16};
    public final Container container;
    public final String name;
    public final String path;
    public final Bitmap icon;
    public final File file;
    public final File iconFile;
    public final String wmClass;
    private final JSONObject extraData = new JSONObject();

    public Shortcut(Container container, File file) {
        this.container = container;
        this.file = file;

        if (file.isDirectory()) {
            this.name = file.getName();
            this.path = null;
            this.icon = null;
            this.iconFile = null;
            this.wmClass = "";
        }
        else {
            String execArgs = "";
            Bitmap icon = null;
            File iconFile = null;
            String wmClass = "";
            String section = "";

            int index;
            for (String line : FileUtils.readLines(file, true)) {
                if (line.startsWith("#")) continue;
                if (line.startsWith("[")) {
                    section = line.substring(1, line.indexOf("]"));
                }
                else {
                    index = line.indexOf("=");
                    if (index == -1) continue;
                    String key = line.substring(0, index);
                    String value = line.substring(index+1);

                    if (section.equals("Desktop Entry")) {
                        if (key.equals("Exec")) execArgs = value;
                        if (key.equals("Icon")) {
                            for (short iconSize : ICON_SIZES) {
                                iconFile = new File(container.getIconsDir(iconSize), value+".png");
                                if (iconFile.isFile()) {
                                    BitmapFactory.Options options = null;
                                    if (iconSize >= 256) {
                                        options = new BitmapFactory.Options();
                                        options.inSampleSize = iconSize / 128;
                                    }
                                    icon = BitmapFactory.decodeFile(iconFile.getPath(), options);
                                    break;
                                }
                            }
                        }
                        if (key.equals("StartupWMClass")) wmClass = value;
                    }
                    else if (section.equals("Extra Data")) {
                        try {
                            extraData.put(key, value);
                        }
                        catch (JSONException e) {}
                    }
                }
            }

            this.name = FileUtils.getBasename(file.getPath());
            this.icon = icon;
            this.iconFile = iconFile;
            this.wmClass = wmClass;

            String path = !execArgs.isEmpty() ? StringUtils.unescapeDOSPath(execArgs.substring(execArgs.lastIndexOf("wine ") + 4)) : "";
            index = path.indexOf("start.exe ");
            if (index != -1) path = path.substring(index+10);

            this.path = path;
            Container.checkObsoleteOrMissingProperties(extraData);
        }
    }

    public String getExtra(String name) {
        return getExtra(name, "");
    }

    public String getExtra(String name, String fallback) {
        try {
            return extraData.has(name) ? extraData.getString(name) : fallback;
        }
        catch (JSONException e) {
            return fallback;
        }
    }

    public void putExtra(String name, String value) {
        try {
            if (value != null) {
                extraData.put(name, value);
            }
            else extraData.remove(name);
        }
        catch (JSONException e) {}
    }

    public void saveData() {
        String content = "[Desktop Entry]\n";
        for (String line : FileUtils.readLines(file)) {
            if (line.contains("[Extra Data]")) break;
            if (!line.contains("[Desktop Entry]") && !line.isEmpty()) content += line+"\n";
        }

        if (extraData.length() > 0) {
            content += "\n[Extra Data]\n";
            Iterator<String> keys = extraData.keys();
            while (keys.hasNext()) {
                String key = keys.next();
                try {
                    content += key + "=" + extraData.getString(key) + "\n";
                }
                catch (JSONException e) {}
            }
        }

        FileUtils.writeString(file, content);
    }

    public boolean isLinkPath() {
        return path.endsWith(".lnk") || path.contains("://");
    }

    public File getLinkFile() {
        if (isLinkPath()) {
            return new File(WineUtils.dosToUnixPath(path, container));
        }
        else {
            String name = file.getName().replace(".desktop", ".lnk");
            return new File(file.getParentFile(), name);
        }
    }

    public void remove() {
        if (file.isDirectory()) {
            FileUtils.delete(file);
        }
        else {
            File linkFile = getLinkFile();
            if (file.delete()) {
                if (iconFile != null) iconFile.delete();
                if (linkFile.isFile()) linkFile.delete();
            }
        }
    }

    public static String escapeDesktopExecPath(String dosPath) {
        StringBuilder sb = new StringBuilder(dosPath.length() * 2);
        for (int i = 0; i < dosPath.length(); i++) {
            char c = dosPath.charAt(i);
            if (c == '\\') {
                // unescapeDOSPath runs two backslash passes plus \\ -> \
                sb.append("\\\\\\\\");
            }
            else if (c == ' ' && (i == 0 || dosPath.charAt(i - 1) != '\\')) {
                sb.append("\\\\ ");
            }
            else sb.append(c);
        }
        return sb.toString();
    }

    public static short resolveIconSize(int size) {
        for (int i = ICON_SIZES.length - 1; i >= 0; i--) {
            if (size <= ICON_SIZES[i]) return ICON_SIZES[i];
        }
        return ICON_SIZES[0];
    }

    public static String buildDesktopEntry(String name, String dosPath, String iconName, String wmClass, String execArgs) {
        StringBuilder sb = new StringBuilder();
        sb.append("[Desktop Entry]\n");
        sb.append("Name=").append(name).append("\n");
        sb.append("Exec=env WINEPREFIX=\"").append(RootFS.WINEPREFIX).append("\" wine ")
          .append(escapeDesktopExecPath(dosPath)).append("\n");
        sb.append("Type=Application\n");
        sb.append("StartupNotify=true\n");
        if (iconName != null && !iconName.isEmpty()) {
            sb.append("Icon=").append(iconName).append("\n");
        }
        if (wmClass != null && !wmClass.isEmpty()) {
            sb.append("StartupWMClass=").append(wmClass).append("\n");
        }
        String sanitizedArgs = execArgs != null ? execArgs.replaceAll("[\r\n]+", " ").trim() : "";
        if (!sanitizedArgs.isEmpty()) {
            sb.append("\n[Extra Data]\n");
            sb.append("execArgs=").append(sanitizedArgs).append("\n");
        }
        return sb.toString();
    }

    public static String normalizeDosPath(String dosPath) {
        return dosPath != null ? dosPath.replaceAll("/+", "\\\\") : "";
    }

    public static boolean isValidDosTargetPath(String dosPath) {
        return normalizeDosPath(dosPath).matches("^[A-Za-z]:\\\\.+");
    }

    public static boolean canCreateFromFile(boolean isFile, String path, MSLink.LinkInfo linkInfo) {
        if (!isFile || path == null || path.isEmpty()) return false;
        String extension = FileUtils.getExtension(path).toLowerCase(Locale.ENGLISH);
        if (extension.equals("exe") || extension.equals("bat") || extension.equals("cmd")) return true;
        if (extension.equals("lnk")) {
            return linkInfo != null && !linkInfo.isDirectory && isValidDosTargetPath(linkInfo.targetPath);
        }
        return false;
    }

    static String buildIconName(String exeName) {
        String safeBase = StringUtils.clearReservedChars(FileUtils.getBasename(exeName)).replaceAll("\\s+", "_");
        if (safeBase.isEmpty()) safeBase = "shortcut";
        return UUID.randomUUID().toString().replace("-", "").substring(0, 8) + "_" + safeBase;
    }

    static final class TargetSpec {
        final String dosPath;
        final String execArgs;
        final String iconLocation;
        final int iconIndex;
        final int fileSize;

        TargetSpec(String dosPath, String execArgs, String iconLocation, int iconIndex, int fileSize) {
            this.dosPath = dosPath;
            this.execArgs = execArgs;
            this.iconLocation = iconLocation;
            this.iconIndex = iconIndex;
            this.fileSize = fileSize;
        }
    }

    public static MSLink.LinkInfo extractLinkInfoSafe(File file) {
        // Shell Link Header is fixed at 76 (0x4c) bytes; anything smaller or truncated cannot be valid
        if (file == null || !file.isFile() || file.length() < 0x4c) return null;
        try {
            return MSLink.extractLinkInfo(file);
        }
        catch (BufferUnderflowException | IndexOutOfBoundsException | IllegalArgumentException | NegativeArraySizeException e) {
            return null;
        }
    }

    static TargetSpec resolveTarget(File sourceFile, String nonLinkDosPath, int resolvedLinkFileSize) {
        if (sourceFile == null || !sourceFile.isFile()) return null;
        String extension = FileUtils.getExtension(sourceFile.getName()).toLowerCase(Locale.ENGLISH);
        if (extension.equals("lnk")) {
            MSLink.LinkInfo srcLink = extractLinkInfoSafe(sourceFile);
            if (srcLink == null || srcLink.isDirectory || !isValidDosTargetPath(srcLink.targetPath)) {
                return null;
            }
            String targetDosPath = normalizeDosPath(srcLink.targetPath);
            String iconLocation = (srcLink.iconLocation != null && !srcLink.iconLocation.isEmpty())
                ? srcLink.iconLocation : targetDosPath;
            int iconIndex = srcLink.iconIndex > 0 ? srcLink.iconIndex - 1 : 0;
            return new TargetSpec(targetDosPath, srcLink.arguments, iconLocation, iconIndex, resolvedLinkFileSize);
        }
        if (!isValidDosTargetPath(nonLinkDosPath)) return null;
        String targetDosPath = normalizeDosPath(nonLinkDosPath);
        int fileSize = (int)Math.min(sourceFile.length(), Integer.MAX_VALUE);
        return new TargetSpec(targetDosPath, null, targetDosPath, 0, fileSize);
    }

    private static boolean isSameFile(File a, File b) {
        try {
            return a.getCanonicalFile().equals(b.getCanonicalFile());
        }
        catch (IOException e) {
            return a.getAbsoluteFile().equals(b.getAbsoluteFile());
        }
    }

    public static CreateResult create(Container container, File sourceFile, Bitmap icon) {
        if (container == null || sourceFile == null || !sourceFile.isFile()) return CreateResult.FAILED;

        String extension = FileUtils.getExtension(sourceFile.getName()).toLowerCase(Locale.ENGLISH);
        String nonLinkDosPath = extension.equals("lnk") ? null : WineUtils.unixToDOSPath(sourceFile.getPath(), container);
        TargetSpec spec = resolveTarget(sourceFile, nonLinkDosPath, 0);
        if (spec == null) return CreateResult.FAILED;

        int fileSize = spec.fileSize;
        if (extension.equals("lnk")) {
            File resolvedTarget = new File(WineUtils.dosToUnixPath(spec.dosPath, container));
            if (resolvedTarget.isFile()) fileSize = (int)Math.min(resolvedTarget.length(), Integer.MAX_VALUE);
        }

        File desktopDir = new File(container.getUserDir(), "Desktop");
        File iconsRootDir = new File(container.getRootDir(), ".local/share/icons/hicolor");
        return createAtDesktop(desktopDir, sourceFile, spec.dosPath, spec.execArgs, spec.iconLocation, spec.iconIndex, fileSize, iconsRootDir, icon);
    }

    static synchronized CreateResult createAtDesktop(File desktopDir, File sourceFile, String targetDosPath, String execArgs,
                                                     String iconLocation, int iconIndex, int fileSize, File iconsRootDir, Bitmap icon) {
        if (desktopDir == null || sourceFile == null || !sourceFile.isFile()) return CreateResult.FAILED;

        String shortcutName = StringUtils.clearReservedChars(FileUtils.getBasename(sourceFile.getName())).trim();
        if (shortcutName.isEmpty()) return CreateResult.FAILED;

        if (!isValidDosTargetPath(targetDosPath)) return CreateResult.FAILED;
        targetDosPath = normalizeDosPath(targetDosPath);
        if (!desktopDir.isDirectory() && !desktopDir.mkdirs()) return CreateResult.FAILED;

        File desktopFile = new File(desktopDir, shortcutName + ".desktop");
        if (desktopFile.exists()) return CreateResult.ALREADY_EXISTS;

        File linkFile = new File(desktopDir, shortcutName + ".lnk");
        boolean createdLink = false;
        if (!isSameFile(sourceFile, linkFile)) {
            MSLink.LinkInfo linkInfo = new MSLink.LinkInfo();
            linkInfo.targetPath = targetDosPath;
            linkInfo.arguments = execArgs;
            linkInfo.iconLocation = (iconLocation != null && !iconLocation.isEmpty()) ? iconLocation : targetDosPath;
            linkInfo.iconIndex = iconIndex;
            linkInfo.fileSize = fileSize;
            linkInfo.isDirectory = false;
            if (!MSLink.createFile(linkInfo, linkFile)) return CreateResult.FAILED;
            createdLink = true;
        }

        String exeName = FileUtils.getName(targetDosPath);
        String wmClass = exeName.toLowerCase(Locale.ENGLISH);

        String iconName = null;
        File savedIconFile = null;
        if (icon != null && iconsRootDir != null) {
            short iconSize = resolveIconSize(Math.max(icon.getWidth(), icon.getHeight()));
            File iconsDir = new File(iconsRootDir, iconSize + "x" + iconSize + "/apps");
            if (iconsDir.isDirectory() || iconsDir.mkdirs()) {
                String candidateName = buildIconName(exeName);
                File candidateFile = new File(iconsDir, candidateName + ".png");
                if (ImageUtils.save(icon, candidateFile, Bitmap.CompressFormat.PNG, 100)) {
                    iconName = candidateName;
                    savedIconFile = candidateFile;
                }
            }
        }

        String content = buildDesktopEntry(shortcutName, targetDosPath, iconName, wmClass, execArgs);
        if (!FileUtils.writeString(desktopFile, content)) {
            if (createdLink) linkFile.delete();
            if (savedIconFile != null) savedIconFile.delete();
            return CreateResult.FAILED;
        }
        return CreateResult.CREATED;
    }
}
