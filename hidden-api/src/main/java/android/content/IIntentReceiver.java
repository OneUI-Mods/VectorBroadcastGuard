package android.content;

import android.os.Bundle;
import android.os.IInterface;
import android.os.RemoteException;

/** コンパイル用の宣言のみ。実装は Android フレームワークが提供する。 */
public interface IIntentReceiver extends IInterface {
    void performReceive(Intent intent, int resultCode, String data, Bundle extras,
                        boolean ordered, boolean sticky, int sendingUser) throws RemoteException;
}
