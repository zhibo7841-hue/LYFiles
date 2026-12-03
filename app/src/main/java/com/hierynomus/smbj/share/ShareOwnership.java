package com.hierynomus.smbj.share;

import com.hierynomus.mssmb2.SMB2MessageCommandCode;
import com.hierynomus.mssmb2.SMBApiException;
import com.hierynomus.smbj.connection.AuthenticatedTransportFactory;
import com.hierynomus.smbj.connection.ConnectionAccessor.CreditsNotAcquired;

/** Exceptional exit from the pinned SMBJ CREATE/CLOSE exchange, before returning to a job. */
public final class ShareOwnership {
    private ShareOwnership() {}

    public static RuntimeException onFailure(RuntimeException failure, Share share, boolean creating) {
        if (creating && failure instanceof CreditsNotAcquired) return failure;
        // Share.receive already correlated and validated a negative CREATE response. No open was granted.
        if (creating && failure instanceof SMBApiException
                && ((SMBApiException) failure).getFailedCommand() == SMB2MessageCommandCode.SMB2_CREATE) {
            return failure;
        }
        // FILE_CLOSED and success already returned normally. All other CLOSE failures leave ownership uncertain.
        AuthenticatedTransportFactory.retire(share.getTreeConnect().getSession().getConnection(), failure);
        return failure;
    }
}
