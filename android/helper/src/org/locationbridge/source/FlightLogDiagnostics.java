package org.locationbridge.source;

import java.util.HashMap;
import java.util.Map;

/** Recording-local counters. LocationService serializes access and supplies fixed provider/caller names. */
final class FlightLogDiagnostics {
    private static final class Provider {
        long callbacks, accepted, lastCallback, lastMeasurement, lastAccepted;
        double accuracy;
        String result;
        final Map<String,Long> rejected=new HashMap<>();

        Map<String,Object> snapshot() {
            Map<String,Object> row=new HashMap<>();
            row.put("callbacks",callbacks);
            row.put("accepted",accepted);
            row.put("last_callback_ns",lastCallback);
            row.put("last_measurement_ns",lastMeasurement);
            if (accepted>0) row.put("last_accepted_ns",lastAccepted);
            if (Double.isFinite(accuracy) && accuracy>=0) row.put("last_accuracy_m",accuracy);
            row.put("last_result",result);
            row.put("rejected",new HashMap<>(rejected));
            return row;
        }
    }

    private static final class Poll {
        long count, empty, lastPoll, earlyCount, lastEarly, elapsed, sequence;
        String source;

        Map<String,Object> snapshot() {
            Map<String,Object> row=new HashMap<>();
            row.put("count",count);
            row.put("empty",empty);
            row.put("last_poll_ns",lastPoll);
            row.put("early_count",earlyCount);
            if (earlyCount>0) row.put("last_early_ns",lastEarly);
            if (source!=null) {
                row.put("source",source);
                row.put("elapsed_ns",elapsed);
                row.put("sequence",sequence);
            }
            return row;
        }
    }

    private final Map<String,Provider> providers=new HashMap<>();
    private final Map<String,Poll> polls=new HashMap<>();

    void callback(String name,long now,long measurement,double accuracy,String result) {
        Provider p=providers.computeIfAbsent(name,key -> new Provider());
        p.callbacks++;
        p.lastCallback=now;
        p.lastMeasurement=measurement;
        p.accuracy=accuracy;
        p.result=result;
        if ("eligible".equals(result)) {
            p.accepted++;
            p.lastAccepted=now;
        } else p.rejected.merge(result,1L,Long::sum);
    }

    void poll(String caller,long now,PositionPublication.Output out,boolean early) {
        Poll p=polls.computeIfAbsent(caller,key -> new Poll());
        p.count++;
        p.lastPoll=now;
        if (out==null) {
            p.empty++;
            p.source=null;
            return;
        }
        p.source=out.source;
        p.elapsed=out.elapsed;
        p.sequence=out.sequence;
        if (early && out.prediction!=null) {
            p.earlyCount++;
            p.lastEarly=now;
        }
    }

    Map<String,Object> snapshot() {
        Map<String,Object> result=new HashMap<>(), inputs=new HashMap<>(), readers=new HashMap<>();
        providers.forEach((name,provider) -> inputs.put(name,provider.snapshot()));
        polls.forEach((name,poll) -> readers.put(name,poll.snapshot()));
        result.put("providers",inputs);
        result.put("polls",readers);
        return result;
    }
}
