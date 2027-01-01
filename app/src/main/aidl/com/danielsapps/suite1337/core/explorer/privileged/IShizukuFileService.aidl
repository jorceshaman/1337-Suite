package com.danielsapps.suite1337.core.explorer.privileged;

import android.os.ParcelFileDescriptor;

interface IShizukuFileService {
    int getUid() = 1;
    ParcelFileDescriptor listDirectoryPipe(String path, boolean includeHidden) = 2;
    String statJson(String path) = 3;
    String inspectPosixJson(String path) = 4;
    ParcelFileDescriptor openReadFd(String path) = 5;
    ParcelFileDescriptor openWriteFd(String path, boolean append) = 6;
    String createDirectoryJson(String parentPath, String name) = 7;
    String renameJson(String path, String newName) = 8;
    boolean deletePath(String path, boolean recursive) = 9;
    boolean chmodPath(String path, int octalMode, boolean recursive) = 10;
    long[] getStatFs(String path) = 11;
    String installPackageSessionFromFds(in ParcelFileDescriptor[] apkFds, in long[] apkSizes, in String[] splitNames) = 12;
    String installPackageSessionFromFdsWithFlags(in ParcelFileDescriptor[] apkFds, in long[] apkSizes, in String[] splitNames, boolean allowDowngrade) = 13;
    String runPackageCommand(String action, String packageName) = 14;
    ParcelFileDescriptor openLogcatPipe(String minPriority, String tagFilter, int pidFilter) = 15;
    String runPermissionCommand(String action, String packageName, String target, String mode, int userId) = 16;
    String trimCaches(long desiredFreeBytes) = 17;

    void destroy() = 16777114;
}
