package com.airsim.phonecontrol;

import java.util.HashSet;
import java.util.Set;

/** One SMS transport lifetime. Only the serial uploader writes, the UI reads an immutable summary. */
final class CloudSMSStatus {
    enum Result {
        NONE, RETRYING, SENT, RECOVERED, REJECTED
    }

    record Summary(Result result, int retrying) {
        static final Summary EMPTY = new Summary(Result.NONE, 0);

        String description() {
            return switch (result) {
                case NONE -> "暂无上传记录";
                case RETRYING -> retrying + " 条待重试";
                case SENT -> "最近一条已送达服务器";
                case RECOVERED -> "重试成功，已送达服务器";
                case REJECTED -> "服务器拒绝了最近一条，不再重试";
            };
        }
    }

    interface Request { StandaloneRelayClient.Response post(String id) throws Exception; }

    private final long epoch;
    private final RelayEgressGate.Generation generation;
    private final Set<String> failures = new HashSet<>();
    private volatile Summary summary = Summary.EMPTY;
    private String attempting;

    private CloudSMSStatus(long epoch, RelayEgressGate.Generation generation) {
        this.epoch = epoch;
        this.generation = generation;
    }

    static CloudSMSStatus forConnection(CloudSMSStatus previous, long epoch, RelayEgressGate.Generation generation) {
        if (!generation.isCurrent()) return null;
        return previous != null && previous.epoch == epoch && previous.generation.isCurrent()
                ? previous : new CloudSMSStatus(epoch, generation);
    }

    Summary summary() { return generation.isCurrent() ? summary : Summary.EMPTY; }

    CloudSMSUploader.Sender observe(Set<String> pending, Request request) {
        // Keep at most the store's pending set. Eviction is not a successful retry.
        if (failures.retainAll(pending)) publish(Result.NONE);
        return id -> {
            attempting = id;
            // Same success and exception paths as postJSON, including blank and malformed bodies.
            request.post(id).json();
        };
    }

    // Only the uploader decides which callback runs, after its cancellation checks.
    Result settled(String id) {
        Result result = failures.remove(id) ? Result.RECOVERED : Result.SENT;
        publish(result);
        return result;
    }

    void rejected(String id) {
        failures.remove(id);
        publish(Result.REJECTED);
    }

    Result retrying() {
        failures.add(attempting);
        publish(Result.RETRYING);
        return Result.RETRYING;
    }

    private void publish(Result latest) {
        // Never let a newer SMS hide a retry. New messages are normally attempted first.
        Result visible = failures.isEmpty() ? latest : Result.RETRYING;
        summary = new Summary(visible, failures.size());
        attempting = null;
    }
}
