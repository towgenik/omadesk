package moe.shizuku.server;
import android.os.Bundle;
interface IShizukuApplication {
    oneway void bindApplication(in Bundle data) = 2;
    oneway void dispatchRequestPermissionResult(int requestCode, in Bundle data) = 3;
    oneway void showPermissionConfirmation(int requestUid, int requestPid, String requestPackageName, int requestCode) = 10001;
}
