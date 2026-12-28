/*  Copyright (C) 2024 Yoran Vulker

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
    along with this program.  If not, see <http://www.gnu.org/licenses/>. */
package nodomain.freeyourgadget.gadgetbridge.service.devices.xiaomi;

import android.bluetooth.BluetoothSocket;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.VisibleForTesting;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ThreadLocalRandom;

import nodomain.freeyourgadget.gadgetbridge.BuildConfig;
import nodomain.freeyourgadget.gadgetbridge.service.btbr.BtBRAction;
import nodomain.freeyourgadget.gadgetbridge.service.btbr.TransactionBuilder;
import nodomain.freeyourgadget.gadgetbridge.service.btbr.actions.FunctionAction;
import nodomain.freeyourgadget.gadgetbridge.service.btbr.actions.WriteAction;
import nodomain.freeyourgadget.gadgetbridge.util.GB;

import static nodomain.freeyourgadget.gadgetbridge.service.devices.xiaomi.XiaomiSppPacketV2.PACKET_PREAMBLE;
import static nodomain.freeyourgadget.gadgetbridge.service.devices.xiaomi.XiaomiSppPacketV2.PACKET_TYPE_ACK;
import static nodomain.freeyourgadget.gadgetbridge.service.devices.xiaomi.XiaomiSppPacketV2.PACKET_TYPE_DATA;
import static nodomain.freeyourgadget.gadgetbridge.service.devices.xiaomi.XiaomiSppPacketV2.PACKET_TYPE_NACK;
import static nodomain.freeyourgadget.gadgetbridge.service.devices.xiaomi.XiaomiSppPacketV2.PACKET_TYPE_SESSION_CONFIG;

/**
 * Data packets are delivered go-back-N: the watch accepts them strictly in sequence and acks
 * cumulatively, so a packet that reaches it out of order is dropped together with everything
 * sent after it until the missing one is resent.
 */
public class XiaomiSppProtocolV2 extends AbstractXiaomiSppProtocol {
    private static final Logger LOG = LoggerFactory.getLogger(XiaomiSppProtocolV2.class);

    /// Same value as the send timeout announced in the session config.
    static final long RESEND_TIMEOUT_MILLIS = 10_000L;
    /// Resend timeouts in a row without any ack before the link is considered dead.
    static final int MAX_TIMEOUTS_WITHOUT_ACK = 3;

    private final XiaomiSppSupport support;
    private final XiaomiSppV2SendWindow sendWindow = new XiaomiSppV2SendWindow();
    private final Handler timeoutHandler = new Handler(Looper.getMainLooper());
    private final Runnable timeoutRunnable = this::onResendTimeout;
    private boolean timeoutPending = false;
    private int timeoutsWithoutAck = 0;
    /// Window announced by the watch in its session config, -1 until received.
    private volatile int deviceTxWin = -1;
    /// Send timeout announced by the watch in its session config, -1 until received.
    private volatile int deviceSendTimeout = -1;
    /// Incremented on dispose, so actions queued for a previous session do not send.
    private volatile int generation = 0;
    private final XiaomiRobustnessPolicy.ReceiveSeqTracker receiveSeq =
            new XiaomiRobustnessPolicy.ReceiveSeqTracker();
    private final XiaomiRobustnessPolicy.ResendGate resendGate =
            new XiaomiRobustnessPolicy.ResendGate();
    /// Resends since the last ack progress; drives resend rotation
    /// so frames behind an unacked head are not starved.
    private int resendAttemptsWithoutAck = 0;

    public XiaomiSppProtocolV2(final XiaomiSppSupport support) {
        this.support = support;
    }

    @VisibleForTesting
    protected void queue(final String taskName, final BtBRAction action) {
        support.commsSupport.createTransactionBuilder(taskName)
                .add(action)
                .queue();
    }

    /// Ends the connection so the regular reconnect logic takes over.
    @VisibleForTesting
    protected void dropConnection() {
        support.commsSupport.dropConnection();
    }

    /// Whether to pretend the next frame in the given direction got lost (debug builds only).
    @VisibleForTesting
    protected boolean simulatePacketLoss(final boolean outbound) {
        if (!BuildConfig.DEBUG) {
            return false;
        }
        final int percentage = support.commsSupport.getDevicePrefs().getInt(
                outbound ? "pref_debug_drop_packet_percentage_out" : "pref_debug_drop_packet_percentage_in",
                0
        );
        return percentage > 0 && ThreadLocalRandom.current().nextInt(100) < percentage;
    }

    private void sendAck(final int sequenceNumber) {
        final byte[] frame = new XiaomiSppPacketV2.AckPacket.Builder()
                .setSequenceNumber(sequenceNumber)
                .build()
                .encode(null);
        queue(String.format(Locale.ROOT, "send ack for %d", sequenceNumber),
                new FunctionAction(socket -> writeFrame(socket, frame)));
    }

    private boolean writeFrame(final BluetoothSocket socket, final byte[] frame) {
        if (simulatePacketLoss(true)) {
            LOG.warn("Simulating dropped outbound packet type={} seq={}", frame[2] & 0x0f, frame[3] & 0xff);
            return true;
        }
        return new WriteAction(frame).run(socket);
    }

    @Override
    public void reset() {
        dispose();
    }

    @Override
    public void dispose() {
        synchronized (timeoutRunnable) {
            timeoutHandler.removeCallbacks(timeoutRunnable);
            timeoutPending = false;
            timeoutsWithoutAck = 0;
        }
        sendWindow.clear();
        receiveSeq.reset();
        resendGate.reset();
        deviceTxWin = -1;
        deviceSendTimeout = -1;
        generation++;
    }

    @Override
    public int findNextPacketOffset(byte[] buffer) {
        for (int i = 1; i < buffer.length; i++) {
            if (buffer[i] == PACKET_PREAMBLE[0])
                return i;
        }

        return -1;
    }

    @Override
    public ParseResult processPacket(byte[] rxBuf) {
        if (rxBuf.length < 8) {
            LOG.debug("processPacket(): not enough bytes in buffer to process packet (got {} of required {} bytes)",
                    rxBuf.length,
                    8);
            return new ParseResult(ParseResult.Status.Incomplete);
        }

        final ByteBuffer buffer = ByteBuffer.wrap(rxBuf).order(ByteOrder.LITTLE_ENDIAN);
        final byte[] headerMagic = new byte[PACKET_PREAMBLE.length];
        buffer.get(headerMagic);

        if (!Arrays.equals(PACKET_PREAMBLE, headerMagic)) {
            LOG.warn("processPacket(): invalid header magic (expected {}, got {})",
                    GB.hexdump(PACKET_PREAMBLE),
                    GB.hexdump(headerMagic));
            return new ParseResult(ParseResult.Status.Invalid);
        }

        buffer.get(); // flags and packet type
        buffer.get(); // packet sequence number
        final int packetSize = 8 + (buffer.getShort() & 0xffff);
        buffer.getShort(); // checksum

        if (rxBuf.length < packetSize) {
            LOG.debug("processPacket(): missing {} bytes (got {}/{} bytes)",
                    packetSize - rxBuf.length,
                    rxBuf.length,
                    packetSize);
            return new ParseResult(ParseResult.Status.Incomplete);
        }

        final XiaomiSppPacketV2 decodedPacket = XiaomiSppPacketV2.decode(rxBuf);
        if (decodedPacket != null && simulatePacketLoss(false)) {
            LOG.warn("Simulating dropped inbound packet type={} seq={}",
                    decodedPacket.getPacketType(),
                    decodedPacket.getSequenceNumber());
        } else if (decodedPacket != null) {
            switch (decodedPacket.getPacketType()) {
                case PACKET_TYPE_SESSION_CONFIG: {
                    final XiaomiSppPacketV2.SessionConfigPacket sessionConfig =
                            (XiaomiSppPacketV2.SessionConfigPacket) decodedPacket;
                    if (sessionConfig.getOpCode()
                            == XiaomiSppPacketV2.SessionConfigPacket.OPCODE_START_SESSION_RESPONSE) {
                        deviceTxWin = sessionConfig.getTxWin();
                        deviceSendTimeout = sessionConfig.getSendTimeout();
                    }
                    XiaomiConnectionDiagnostics.onSessionConfig(sessionConfig.getTxWin());
                    LOG.info("Received session config, opcode={}, maxPacketSize={}, txWin={}, sendTimeout={}",
                            sessionConfig.getOpCode(),
                            sessionConfig.getMaxPacketSize(),
                            sessionConfig.getTxWin(),
                            sessionConfig.getSendTimeout());
                    XiaomiConnectionDiagnostics.event("session config opcode="
                            + sessionConfig.getOpCode() + " txWin=" + sessionConfig.getTxWin());
                    if (sessionConfig.getOpCode()
                            == XiaomiSppPacketV2.SessionConfigPacket.OPCODE_START_SESSION_RESPONSE) {
                        // New session: sequence space restarts.
                        receiveSeq.reset();
                        support.getAuthService().startEncryptedHandshake();
                    } else {
                        XiaomiConnectionDiagnostics.event("session config not start-response, auth not restarted");
                    }
                    break;
                }
                case PACKET_TYPE_DATA: {
                    XiaomiSppPacketV2.DataPacket dataPacket = (XiaomiSppPacketV2.DataPacket) decodedPacket;
                    // Ack first: the handler may queue the whole
                    // initialization burst, and the ack must not wait
                    // behind it in the FIFO write queue.
                    sendAck(decodedPacket.getSequenceNumber());
                    XiaomiConnectionDiagnostics.onAck(true);
                    final int seqCheck = receiveSeq.check(decodedPacket.getSequenceNumber());
                    if (seqCheck == 1) {
                        XiaomiConnectionDiagnostics.onProcessed(
                                XiaomiRobustnessPolicy.HandleResult.DROPPED_DUPLICATE,
                                -1, decodedPacket.getSequenceNumber());
                        break;
                    }
                    if (seqCheck == 2) {
                        XiaomiConnectionDiagnostics.onSeqGap();
                    }
                    try {
                        support.onPacketReceived(dataPacket.getChannel(), dataPacket.getPayloadBytes(support.getAuthService()));
                    } catch (final Exception ex) {
                        XiaomiConnectionDiagnostics.onDecryptFailure();
                        LOG.error("Exception while handling received packet", ex);
                    }
                    break;
                }
                case PACKET_TYPE_ACK:
                    LOG.debug("receive ack for packet {}", decodedPacket.getSequenceNumber());
                    onAck(decodedPacket.getSequenceNumber());
                    break;
                case PACKET_TYPE_NACK:
                    onNack(decodedPacket.getSequenceNumber());
                    break;
                default:
                    XiaomiConnectionDiagnostics.onUnknownChannel();
                    LOG.warn("Unhandled packet with type {} (decoded type {})", decodedPacket.getPacketType(), decodedPacket.getClass().getSimpleName());
                    break;
            }
        }

        return new ParseResult(ParseResult.Status.Complete, packetSize);
    }

    private void onAck(final int sequenceNumber) {
        XiaomiConnectionDiagnostics.onAck(false);
        if (sendWindow.onAck(sequenceNumber) > 0) {
            onAckProgress();
        }
    }

    private void onNack(final int expectedSequenceNumber) {
        onAck((expectedSequenceNumber - 1) & 0xff);

        if (sendWindow.getOldestUnacked() != expectedSequenceNumber) {
            LOG.warn("receive nack, watch expects packet {}, which is not pending", expectedSequenceNumber);
            return;
        }

        LOG.warn("receive nack, watch expects packet {}, resending", expectedSequenceNumber);
        queueResend(String.format(Locale.ROOT, "resend from %d", expectedSequenceNumber));
    }

    private void queueResend(final String taskName) {
        final int expected = sendWindow.getOldestUnacked();
        if (expected < 0
                || !resendGate.tryBegin(expected, System.currentTimeMillis(), 1_000L)) {
            XiaomiConnectionDiagnostics.event("resend suppressed duplicate seq=" + expected);
            return;
        }
        final int resendGeneration = generation;
        queue(taskName, new FunctionAction(socket -> {
            try {
                if (resendGeneration != generation) {
                    return true;
                }
                return resendUnacked(socket);
            } finally {
                resendGate.finish(expected);
            }
        }));
    }

    private boolean resendUnacked(final BluetoothSocket socket) {
        final List<byte[]> frames = sendWindow.getUnackedFrames();
        // Respect the announced window on resend too: never write
        // more unacked frames than the window allows. The oldest
        // frame is always resent; the rest of the window rotates
        // through the remaining frames on repeated attempts without
        // ack progress, so they are not starved behind the head.
        final int limit = XiaomiRobustnessPolicy.effectiveWindowLimit(
                deviceTxWin,
                XiaomiConnectionDiagnostics.effectiveCondition().windowPacing,
                XiaomiSppV2SendWindow.MAX_TRACKED_FRAMES);
        final int[] indices = XiaomiRobustnessPolicy.resendIndices(
                frames.size(), limit, resendAttemptsWithoutAck++);
        LOG.debug("resending {} of {} unacked packets", indices.length, frames.size());
        XiaomiConnectionDiagnostics.event("resend count=" + indices.length
                + " attempt=" + resendAttemptsWithoutAck);
        boolean ok = true;
        for (final int index : indices) {
            if (!writeFrame(socket, frames.get(index))) {
                ok = false;
                break;
            }
        }
        // A write failure must not stop the resend timer.
        armResendTimeout();
        return ok;
    }

    private void onAckProgress() {
        resendAttemptsWithoutAck = 0;
        synchronized (timeoutRunnable) {
            timeoutsWithoutAck = 0;
            timeoutHandler.removeCallbacks(timeoutRunnable);
            timeoutPending = false;
        }
        if (!sendWindow.isEmpty()) {
            armResendTimeout();
        }
    }

    private void armResendTimeout() {
        synchronized (timeoutRunnable) {
            if (!timeoutPending) {
                timeoutPending = true;
                timeoutHandler.postDelayed(timeoutRunnable, RESEND_TIMEOUT_MILLIS);
            }
        }
    }

    private void onResendTimeout() {
        final int timeouts;
        synchronized (timeoutRunnable) {
            timeoutPending = false;
            if (sendWindow.isEmpty()) {
                timeoutsWithoutAck = 0;
                return;
            }
            timeouts = ++timeoutsWithoutAck;
        }

        if (timeouts >= MAX_TIMEOUTS_WITHOUT_ACK) {
            LOG.warn("no ack for packet {} after {} timeouts, dropping the connection", sendWindow.getOldestUnacked(), timeouts);
            dispose();
            dropConnection();
            return;
        }

        LOG.warn("no ack for packet {} within {} ms, resending", sendWindow.getOldestUnacked(), RESEND_TIMEOUT_MILLIS);
        queueResend(String.format(Locale.ROOT, "resend from %d after timeout", sendWindow.getOldestUnacked()));
    }

    @Override
    public boolean initializeSession() {
        dispose();
        queue("send session config", new WriteAction(XiaomiSppPacketV2.newSessionConfigPacketBuilder()
                .setOpCode(XiaomiSppPacketV2.SessionConfigPacket.OPCODE_START_SESSION_REQUEST)
                .setSequenceNumber(0)
                .build()
                .encode(null)));
        return false;
    }

    @Override
    public void writePacket(final TransactionBuilder builder, final XiaomiChannelHandler.Channel channel, final byte[] payloadBytes) {
        builder.add(createDataPacketAction(channel, payloadBytes));
    }

    /**
     * The payload is encrypted here, but the sequence number is only taken when the action runs
     * on the queue's write thread, so packets reach the socket in sequence whichever thread
     * queued them.
     */
    BtBRAction createDataPacketAction(final XiaomiChannelHandler.Channel channel, final byte[] payloadBytes) {
        // Identify the command for per-item window-drop recording.
        // Only type/subtype numbers are kept, never payload content.
        int commandType = -1;
        int commandSubtype = -1;
        if (channel == XiaomiChannelHandler.Channel.ProtobufCommand) {
            try {
                final nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto.Command cmd =
                        nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto.Command
                                .parseFrom(payloadBytes);
                commandType = cmd.getType();
                commandSubtype = cmd.hasSubtype() ? cmd.getSubtype() : -1;
            } catch (final Exception e) {
                // Unidentifiable payload: recorded as -1:-1 if dropped.
            }
        }
        final byte[] packetPayload = XiaomiSppPacketV2.newDataPacketBuilder()
                .setChannel(channel)
                .setOpCode(XiaomiSppPacketV2.DataPacket.getOpCodeForChannel(channel))
                .setPayload(payloadBytes)
                .build()
                .getPacketPayloadBytes(support.getAuthService());

        final int actionGeneration = generation;
        return createDataPacketAction(channel, packetPayload, actionGeneration,
                System.currentTimeMillis() + 10_000L, commandType, commandSubtype);
    }

    private BtBRAction createDataPacketAction(final XiaomiChannelHandler.Channel channel,
                                              final byte[] packetPayload,
                                              final int actionGeneration,
                                              final long deadlineMs,
                                              final int commandType,
                                              final int commandSubtype) {
        return new FunctionAction(socket -> {
            if (actionGeneration != generation) {
                LOG.warn("dropping queued packet from a previous session");
                return true;
            }
            // Fail-closed window pacing without blocking the write
            // thread: if the window is full, this action re-queues
            // itself at the tail after a short delay, so ack and
            // resend actions queued behind it run first (priority by
            // yielding). After the wait budget the packet is dropped
            // and recorded, never sent outside the window. Auth
            // channel traffic is exempt so the handshake cannot stall
            // before a window is announced.
            if (channel == XiaomiChannelHandler.Channel.ProtobufCommand) {
                final int limit = XiaomiRobustnessPolicy.effectiveWindowLimit(
                        deviceTxWin,
                        XiaomiConnectionDiagnostics.effectiveCondition().windowPacing,
                        XiaomiSppV2SendWindow.MAX_TRACKED_FRAMES);
                if (limit >= 0 && !sendWindow.hasSpace(limit)) {
                    if (System.currentTimeMillis() >= deadlineMs) {
                        XiaomiConnectionDiagnostics.onWindowDropped(
                                commandType, commandSubtype);
                        LOG.warn("tx window {} still full, dropping packet {}:{} (fail-closed)",
                                limit, commandType, commandSubtype);
                        return true;
                    }
                    // Yield: re-queue at the tail so ack/resend actions
                    // behind this one run first.
                    timeoutHandler.postDelayed(() -> {
                        if (actionGeneration == generation) {
                            queue("data packet window wait",
                                    createDataPacketAction(channel, packetPayload,
                                            actionGeneration, deadlineMs,
                                            commandType, commandSubtype));
                        }
                    }, 100L);
                    return true;
                }
            }
            final int sequenceNumber = sendWindow.nextSequenceNumber();
            final byte[] frame = XiaomiSppPacketV2.encodeFrame(PACKET_TYPE_DATA, sequenceNumber, packetPayload);
            final int forgotten = sendWindow.onSent(sequenceNumber, frame);
            if (forgotten > 0) {
                XiaomiConnectionDiagnostics.onForgottenUnacked(forgotten);
                XiaomiConnectionDiagnostics.event("unacked forgotten count=" + forgotten);
            }
            if (channel == XiaomiChannelHandler.Channel.Data) {
                XiaomiConnectionDiagnostics.onDataPacketSent();
            }
            final boolean written = writeFrame(socket, frame);
            armResendTimeout();
            return written;
        });
    }
}
