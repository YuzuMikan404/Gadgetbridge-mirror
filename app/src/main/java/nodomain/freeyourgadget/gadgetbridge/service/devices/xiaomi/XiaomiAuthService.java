/*  Copyright (C) 2023-2024 Andreas Shimokawa, José Rebelo, Yoran Vulker

    This file is part of Gadgetbridge.

    Gadgetbridge is free software: you can redistribute it and/or modify
    it under the terms of the GNU Affero General Public License as published
    by the Free Software Foundation, either version 3 of the License, or
    (at your option) any later version.

    Gadgetbridge is distributed in the hope that it will be useful,
    but WITHOUT ANY WARRANTY; without even the implied warranty of
    MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
    GNU Affero General Public License for more details.

    You should have received a copy of the GNU Affero General Public License
    along with this program.  If not, see <https://www.gnu.org/licenses/>. */
package nodomain.freeyourgadget.gadgetbridge.service.devices.xiaomi;

import static nodomain.freeyourgadget.gadgetbridge.activities.devicesettings.DeviceSettingsPreferenceConst.PREF_XIAOMI_DEVICE_ID;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;

import androidx.annotation.Nullable;

import com.google.protobuf.ByteString;

import org.apache.commons.lang3.ArrayUtils;
import org.apache.commons.lang3.StringUtils;
import org.bouncycastle.shaded.crypto.CryptoException;
import org.bouncycastle.shaded.crypto.engines.AESEngine;
import org.bouncycastle.shaded.crypto.modes.CCMBlockCipher;
import org.bouncycastle.shaded.crypto.params.AEADParameters;
import org.bouncycastle.shaded.crypto.params.KeyParameter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.security.GeneralSecurityException;
import java.security.InvalidKeyException;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Locale;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.SecretKey;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import nodomain.freeyourgadget.gadgetbridge.GBApplication;
import nodomain.freeyourgadget.gadgetbridge.R;
import nodomain.freeyourgadget.gadgetbridge.impl.GBDevice;
import nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.Account;
import nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.Auth;
import nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.CompanionDevice;
import nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto;
import nodomain.freeyourgadget.gadgetbridge.service.devices.xiaomi.services.AbstractXiaomiService;
import nodomain.freeyourgadget.gadgetbridge.util.GB;

public class XiaomiAuthService extends AbstractXiaomiService {
    private static final Logger LOG = LoggerFactory.getLogger(XiaomiAuthService.class);


    public static final int COMMAND_TYPE = 1;

    public static final int CMD_SEND_USERID = 5;
    public static final int CMD_NONCE = 26;
    public static final int CMD_AUTH = 27;

    private boolean encryptionInitialized = false;
    private volatile boolean authenticated = false;

    public boolean isAuthenticated() {
        return authenticated;
    }

    /** Wipe session key material. Called on disconnect, dispose and
     * before every (re-)authentication, so stale keys are never used
     * to encrypt or decrypt a later session. */
    public void clearKeys(final String trigger) {
        authenticated = false;
        encryptionInitialized = false;
        java.util.Arrays.fill(secretKey, (byte) 0);
        java.util.Arrays.fill(nonce, (byte) 0);
        java.util.Arrays.fill(encryptionKey, (byte) 0);
        java.util.Arrays.fill(decryptionKey, (byte) 0);
        java.util.Arrays.fill(encryptionNonce, (byte) 0);
        java.util.Arrays.fill(decryptionNonce, (byte) 0);
        XiaomiConnectionDiagnostics.event("keys cleared trigger=" + trigger);
    }

    @Override
    public void onDisconnect() {
        clearKeys("disconnect");
    }

    @Override
    public void dispose() {
        clearKeys("dispose");
    }
    private boolean checkDecryptionMac = true;

    private final byte[] secretKey = new byte[16];
    private final byte[] nonce = new byte[16];
    private final byte[] encryptionKey = new byte[16];
    private final byte[] decryptionKey = new byte[16];
    private final byte[] encryptionNonce = new byte[4];
    private final byte[] decryptionNonce = new byte[4];

    public XiaomiAuthService(final XiaomiSupport support) {
        super(support);
    }

    public boolean isEncryptionInitialized() {
        return encryptionInitialized;
    }

    protected void startEncryptedHandshake() {
        // Record the trigger before any suppression is considered: the
        // re-authentication path may also be the rescue path that makes
        // capability responses arrive, so it is never removed blindly.
        XiaomiConnectionDiagnostics.event("reauth start encrypted-handshake");
        clearKeys("reauth-start");

        System.arraycopy(getSecretKey(getSupport().getDevice()), 0, secretKey, 0, 16);
        new SecureRandom().nextBytes(nonce);

        final String deviceId = getDevicePrefs().getString(PREF_XIAOMI_DEVICE_ID, "").trim();
        getSupport().sendCommand("auth step 1", buildNonceCommand(nonce, deviceId));
    }

    protected void startClearTextHandshake() {
        XiaomiConnectionDiagnostics.event("reauth start cleartext-handshake");
        clearKeys("reauth-start");
        final var auth = Account.newBuilder()
                .setUserId(getUserId(getSupport().getDevice()))
                .build();

        final var command = XiaomiProto.Command.newBuilder()
                .setType(XiaomiAuthService.COMMAND_TYPE)
                .setSubtype(XiaomiAuthService.CMD_SEND_USERID)
                .setAuth(auth)
                .build();

        getSupport().sendCommand("auth step 1", command);
    }

    @Override
    public void setContext(final Context context) {
        super.setContext(context);
        this.checkDecryptionMac = getCoordinator().checkDecryptionMac();
    }

    @Override
    public XiaomiRobustnessPolicy.HandleResult handleCommand(final XiaomiProto.Command cmd) {
        if (cmd.getType() != COMMAND_TYPE) {
            throw new IllegalArgumentException("Not an auth command");
        }

        switch (cmd.getSubtype()) {
            case CMD_NONCE: {
                if (!cmd.hasAuth() || !cmd.getAuth().hasDeviceVerify()) {
                    LOG.warn("Auth nonce without deviceVerify payload, dropping");
                    return XiaomiRobustnessPolicy.HandleResult.DROPPED_MISSING_REQUIRED;
                }
                LOG.debug("Got watch nonce");

                // Watch nonce
                final XiaomiProto.Command command = handleWatchNonce(cmd.getAuth().getDeviceVerify());

                if (command == null) {
                    getSupport().reportPairingError(getSupport().getContext().getString(R.string.authentication_failed_check_key), true);
                    LOG.error("handleWatchNonce returned null, disconnecting");
                    final GBDevice device = getSupport().getDevice();

                    if (device != null) {
                        GBApplication.deviceService(device).disconnect();
                    }

                    return XiaomiRobustnessPolicy.HandleResult.FAILED;
                }

                getSupport().sendCommand("auth step 2", command);
                break;
            }

            case CMD_AUTH:
            case CMD_SEND_USERID: {
                // Observation only: the encrypted handshake is treated as successful without
                // looking at any status. Log the status fields (presence and value, since an
                // unset proto2 field reads as 0) so a restricted session can be told apart
                // from an accepted one. No key material or identifiers are logged.
                LOG.info("Auth response: subtype={}, status={}/{}, authStatus={}/{}, authStep4={}, unknown1={}/{}, deviceCapability={}/{}, deviceCapability2={}/{}",
                        cmd.getSubtype(),
                        cmd.hasStatus(), cmd.getStatus(),
                        cmd.hasAuth() && cmd.getAuth().hasStatus(), cmd.getAuth().getStatus(),
                        cmd.hasAuth() && cmd.getAuth().hasAuthStep4(),
                        cmd.getAuth().getAuthStep4().hasUnknown1(), cmd.getAuth().getAuthStep4().getUnknown1(),
                        cmd.getAuth().getAuthStep4().hasDeviceCapability(), cmd.getAuth().getAuthStep4().getDeviceCapability(),
                        cmd.getAuth().getAuthStep4().hasDeviceCapability2(), cmd.getAuth().getAuthStep4().getDeviceCapability2());
                // Absent proto2 fields are shown as "absent", not -1:
                // on the observed watch a successful handshake carries
                // no status fields at all.
                XiaomiConnectionDiagnostics.onAuthStatus("subtype=" + cmd.getSubtype()
                        + " status=" + XiaomiRobustnessPolicy.statusDisplay(cmd.hasStatus(), cmd.getStatus())
                        + " authStatus=" + XiaomiRobustnessPolicy.statusDisplay(
                                cmd.hasAuth() && cmd.getAuth().hasStatus(), cmd.getAuth().getStatus())
                        + " unknown1=" + (cmd.getAuth().getAuthStep4().hasUnknown1() ? String.valueOf(cmd.getAuth().getAuthStep4().getUnknown1()) : "absent"));
                final boolean explicitFailure =
                        XiaomiRobustnessPolicy.authStatusIsFailure(cmd.hasStatus(), cmd.getStatus())
                        || XiaomiRobustnessPolicy.authStatusIsFailure(
                                cmd.hasAuth() && cmd.getAuth().hasStatus(), cmd.getAuth().getStatus());
                if (!explicitFailure
                        && (cmd.getSubtype() == CMD_AUTH || cmd.getAuth().getStatus() == 1)) {
                    encryptionInitialized = cmd.getSubtype() == CMD_AUTH;
                    authenticated = true;
                    XiaomiConnectionDiagnostics.event("auth success subtype=" + cmd.getSubtype());

                    LOG.info("Authenticated, further communications are {}", encryptionInitialized ? "encrypted" : "in plaintext");

                    getSupport().getDevice().setUpdateState(GBDevice.State.INITIALIZED, getSupport().getContext());

                    getSupport().onAuthSuccess();
                } else {
                    authenticated = false;
                    XiaomiConnectionDiagnostics.event("auth failure subtype=" + cmd.getSubtype());
                    LOG.warn("Authentication failed, subtype={}, status={}", cmd.getSubtype(), cmd.getStatus());
                    getSupport().reportPairingError(getSupport().getContext().getString(R.string.authentication_failed_check_key), true);

                    final GBDevice device = getSupport().getDevice();
                    if (device != null) {
                        GBApplication.deviceService(device).disconnect();
                    }
                    // An authentication failure is not a handled
                    // command; counting it as processed would make
                    // the three-stage counters lie.
                    return XiaomiRobustnessPolicy.HandleResult.FAILED;
                }
                break;
            }
            default:
                LOG.warn("Unknown auth payload subtype {}", cmd.getSubtype());
                return XiaomiRobustnessPolicy.HandleResult.UNKNOWN_SUBTYPE;
        }
        return XiaomiRobustnessPolicy.HandleResult.HANDLED;
    }

    public byte[] encrypt(final byte[] arr, final int i) {
        final ByteBuffer packetNonce = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
                .put(encryptionNonce)
                .putInt(0)
                .putInt(i);

        try {
            return encrypt(encryptionKey, packetNonce.array(), arr);
        } catch (final CryptoException e) {
            throw new RuntimeException("failed to encrypt", e);
        }
    }

    public byte[] decrypt(final byte[] arr) {
        final ByteBuffer packetNonce = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN);
        packetNonce.put(decryptionNonce);
        packetNonce.putInt(0);
        packetNonce.putInt(0);

        try {
            return decrypt(decryptionKey, packetNonce.array(), arr, checkDecryptionMac);
        } catch (final CryptoException e) {
            throw new RuntimeException("failed to decrypt", e);
        }
    }

    @Nullable
    private XiaomiProto.Command handleWatchNonce(final Auth.DeviceVerify deviceVerify) {
        final byte[] step2hmac = computeAuthStep3Hmac(secretKey, nonce, deviceVerify.getNonce().toByteArray());

        System.arraycopy(step2hmac, 0, decryptionKey, 0, 16);
        System.arraycopy(step2hmac, 16, encryptionKey, 0, 16);
        System.arraycopy(step2hmac, 32, decryptionNonce, 0, 4);
        System.arraycopy(step2hmac, 36, encryptionNonce, 0, 4);


        final byte[] decryptionConfirmation = hmacSHA256(decryptionKey, ArrayUtils.addAll(deviceVerify.getNonce().toByteArray(), nonce));
        if (!Arrays.equals(decryptionConfirmation, deviceVerify.getHmac().toByteArray())) {
            LOG.warn("Watch hmac mismatch");
            return null;
        }

        final var authDeviceInfo = CompanionDevice.newBuilder()
                .setUnknown1(0) // TODO ?
                .setPhoneApiLevel(Build.VERSION.SDK_INT)
                .setPhoneName(Build.MODEL)
                .setUnknown3(224) // TODO ?
                // TODO region should be actual device region?
                .setRegion(Locale.getDefault().getLanguage().substring(0, 2).toUpperCase(Locale.ROOT))
                .build();

        final byte[] encryptedNonces = hmacSHA256(encryptionKey, ArrayUtils.addAll(nonce, deviceVerify.getNonce().toByteArray()));
        final byte[] encryptedDeviceInfo = encrypt(authDeviceInfo.toByteArray(), 0);
        final var appConfirm = Auth.AppConfirm.newBuilder()
                .setEncryptedNonces(ByteString.copyFrom(encryptedNonces))
                .setEncryptedDeviceInfo(ByteString.copyFrom(encryptedDeviceInfo))
                .build();

        final var cmd = XiaomiProto.Command.newBuilder();
        cmd.setType(COMMAND_TYPE);
        cmd.setSubtype(CMD_AUTH);

        final var auth = Account.newBuilder();
        auth.setAppConfirm(appConfirm);

        return cmd.setAuth(auth.build()).build();
    }

    public static XiaomiProto.Command buildNonceCommand(final byte[] nonce, final String deviceId) {
        final var phoneNonce = Auth.AppVerify.newBuilder();
        phoneNonce.setNonce(ByteString.copyFrom(nonce));
        // Wear OS Xiaomi watches (e.g. Watch 5) require the client identity here, or they
        // refuse the handshake and reply with a status instead of a WatchNonce.
        if (deviceId != null && !deviceId.isEmpty()) {
            phoneNonce.setDeviceId(deviceId);
        }

        final var auth = Account.newBuilder();
        auth.setAppVerify(phoneNonce.build());

        final var command = XiaomiProto.Command.newBuilder();
        command.setType(COMMAND_TYPE);
        command.setSubtype(CMD_NONCE);
        command.setAuth(auth.build());
        return command.build();
    }

    public static byte[] computeAuthStep3Hmac(final byte[] secretKey,
                                              final byte[] phoneNonce,
                                              final byte[] watchNonce) {
        final byte[] miwearAuthBytes = "miwear-auth".getBytes();

        final Mac mac;
        try {
            mac = Mac.getInstance("HmacSHA256");
            // Compute the actual key and re-initialize the mac
            mac.init(new SecretKeySpec(ArrayUtils.addAll(phoneNonce, watchNonce), "HmacSHA256"));
            final byte[] hmacKeyBytes = mac.doFinal(secretKey);
            final SecretKeySpec key = new SecretKeySpec(hmacKeyBytes, "HmacSHA256");
            mac.init(key);
        } catch (final NoSuchAlgorithmException | InvalidKeyException e) {
            throw new IllegalStateException("Failed to initialize hmac for auth step 2", e);
        }

        final byte[] output = new byte[64];
        byte[] tmp = new byte[0];
        byte b = 1;
        int i = 0;
        while (i < output.length) {
            mac.update(tmp);
            mac.update(miwearAuthBytes);
            mac.update(b);
            tmp = mac.doFinal();
            for (int j = 0; j < tmp.length && i < output.length; j++, i++) {
                output[i] = tmp[j];
            }
            b++;
        }
        return output;
    }

    protected static byte[] getSecretKey(final GBDevice device) {
        final byte[] authKeyBytes = new byte[16];

        final SharedPreferences sharedPrefs = GBApplication.getDeviceSpecificSharedPrefs(device.getAddress());

        final String authKey = sharedPrefs.getString("authkey", "").trim();
        if (StringUtils.isNotBlank(authKey)) {
            final byte[] srcBytes;
            // Allow both with and without 0x, to avoid user mistakes
            if (authKey.length() == 34 && authKey.startsWith("0x")) {
                srcBytes = GB.hexStringToByteArray(authKey.trim().substring(2));
            } else {
                srcBytes = GB.hexStringToByteArray(authKey.trim());
            }
            System.arraycopy(srcBytes, 0, authKeyBytes, 0, Math.min(srcBytes.length, 16));
        }

        return authKeyBytes;
    }

    protected static String getUserId(final GBDevice device) {
        final SharedPreferences sharedPrefs = GBApplication.getDeviceSpecificSharedPrefs(device.getAddress());

        final String authKey = sharedPrefs.getString("authkey", null);
        if (StringUtils.isNotBlank(authKey)) {
            return authKey;
        }

        return "0000000000";
    }

    protected static byte[] hmacSHA256(final byte[] key, final byte[] input) {
        try {
            final Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(input);
        } catch (final Exception e) {
            throw new RuntimeException("Failed to hmac", e);
        }
    }

    public static byte[] encrypt(final byte[] key, final byte[] nonce, final byte[] payload) throws
            CryptoException {
        final CCMBlockCipher cipher = createBlockCipher(true, new SecretKeySpec(key, "AES"), 32, nonce);
        final byte[] out = new byte[cipher.getOutputSize(payload.length)];
        final int outBytes = cipher.processBytes(payload, 0, payload.length, out, 0);
        cipher.doFinal(out, outBytes);
        return out;
    }

    public static byte[] decrypt(final byte[] key,
                                 final byte[] nonce,
                                 final byte[] encryptedPayload,
                                 final boolean checkMac) throws CryptoException {
        final int macSizeBits = checkMac ? 32 : 0;
        final int actualEncryptedLength = checkMac ? encryptedPayload.length : encryptedPayload.length - 4;
        final CCMBlockCipher cipher = createBlockCipher(false, new SecretKeySpec(key, "AES"), macSizeBits, nonce);
        final byte[] decrypted = new byte[cipher.getOutputSize(actualEncryptedLength)];
        cipher.doFinal(decrypted, cipher.processBytes(encryptedPayload, 0, actualEncryptedLength, decrypted, 0));
        return decrypted;
    }

    public static CCMBlockCipher createBlockCipher(final boolean forEncrypt,
                                                   final SecretKey secretKey,
                                                   final int macSizeBits,
                                                   final byte[] nonce) {
        final AESEngine aesFastEngine = new AESEngine();
        aesFastEngine.init(forEncrypt, new KeyParameter(secretKey.getEncoded()));
        final CCMBlockCipher blockCipher = new CCMBlockCipher(aesFastEngine);
        blockCipher.init(forEncrypt, new AEADParameters(new KeyParameter(secretKey.getEncoded()), macSizeBits, nonce, null));
        return blockCipher;
    }

    public byte[] encryptV2(final byte[] message) {
        try {
            // I wish I was kidding
            return ctrCrypt(Cipher.ENCRYPT_MODE, encryptionKey, encryptionKey, message);
        } catch (final GeneralSecurityException ex) {
            throw new RuntimeException("failed to encrypt message", ex);
        }
    }

    public byte[] decryptV2(final byte[] ciphertext) {
        try {
            // I wish I was kidding
            return ctrCrypt(Cipher.DECRYPT_MODE, decryptionKey, decryptionKey, ciphertext);
        } catch (final GeneralSecurityException ex) {
            throw new RuntimeException("failed to decrypt message", ex);
        }
    }

    public byte[] ctrCrypt(final int op, final byte[] key, final byte[] iv, final byte[] message) throws GeneralSecurityException {
        final Cipher cipher = Cipher.getInstance("AES/CTR/NoPadding");
        cipher.init(
                op,
                new SecretKeySpec(key, "AES"),
                new IvParameterSpec(iv)
        );
        return cipher.doFinal(message);
    }
}
