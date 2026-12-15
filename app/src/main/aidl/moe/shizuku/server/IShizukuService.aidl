package moe.shizuku.server;
import android.os.Bundle;
import moe.shizuku.server.IRemoteProcess;
import moe.shizuku.server.IShizukuApplication;
interface IShizukuService {
    int getVersion() = 2;
    int getUid() = 3;
    int checkPermission(String permission) = 4;
    String getSELinuxContext() = 6;
    String getSystemProperty(String name, String defaultValue) = 7;
    IRemoteProcess newProcess(in String[] cmd, in String[] env, in String dir) = 8;
    void requestPermission(int requestCode) = 15;
    boolean checkSelfPermission() = 16;
    boolean shouldShowRequestPermissionRationale() = 17;
    void attachApplication(IShizukuApplication application, in Bundle args) = 18;
}
