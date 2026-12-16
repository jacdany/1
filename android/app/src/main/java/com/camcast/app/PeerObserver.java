package com.camcast.app;

import org.webrtc.DataChannel;
import org.webrtc.IceCandidate;
import org.webrtc.MediaStream;
import org.webrtc.PeerConnection;
import org.webrtc.RtpReceiver;
import org.webrtc.RtpTransceiver;

/**
 * PeerConnection.Observer adapter.
 *
 * NOTE: this class intentionally has NO @Override annotations.
 * Extra methods (ones the interface does not declare) are then harmless,
 * while a genuinely missing interface method produces a clear compiler
 * error naming it — which keeps blind CI builds easy to fix.
 */
public class PeerObserver implements PeerConnection.Observer {

    public interface Events {
        void onIceGatheringComplete();

        void onRemoteTrack(RtpReceiver receiver, MediaStream[] streams);

        void onConnectionState(PeerConnection.PeerConnectionState state);
    }

    private final Events events;

    public PeerObserver(Events events) {
        this.events = events;
    }

    public void onSignalingChange(PeerConnection.SignalingState state) {
    }

    public void onIceConnectionChange(PeerConnection.IceConnectionState state) {
    }

    public void onIceConnectionReceivingChange(boolean receiving) {
    }

    public void onIceGatheringChange(PeerConnection.IceGatheringState state) {
        if (state == PeerConnection.IceGatheringState.COMPLETE && events != null) {
            events.onIceGatheringComplete();
        }
    }

    public void onAddStream(MediaStream stream) {
    }

    public void onRemoveStream(MediaStream stream) {
    }

    public void onDataChannel(DataChannel dataChannel) {
    }

    public void onRenegotiationNeeded() {
    }

    public void onIceCandidate(IceCandidate candidate) {
    }

    public void onIceCandidatesRemoved(IceCandidate[] candidates) {
    }

    public void onAddTrack(RtpReceiver receiver, MediaStream[] mediaStreams) {
        if (events != null) {
            events.onRemoteTrack(receiver, mediaStreams);
        }
    }

    public void onConnectionChange(PeerConnection.PeerConnectionState newState) {
        if (events != null) {
            events.onConnectionState(newState);
        }
    }

    public void onSelectedCandidatePairChanged(PeerConnection.CandidatePair pair) {
    }

    public void onTrack(RtpTransceiver transceiver) {
    }
}
