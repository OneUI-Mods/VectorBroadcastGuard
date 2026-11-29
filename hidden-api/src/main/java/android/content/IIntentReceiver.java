package android.content;

import android.os.Bundle;
import android.os.IInterface;
import android.os.RemoteException;

/** Compile-time signature only. The implementation is part of the Android framework. */
public interface IIntentReceiver extends IInterface {
    void performReceive(Intent intent, int resultCode, String data, Bundle extras,
                        boolean ordered, boolean sticky, int sendingUser) throws RemoteException;
}
