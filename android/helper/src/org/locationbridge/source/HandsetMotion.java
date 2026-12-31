package org.locationbridge.source;

import java.util.ArrayDeque;

/** Detect a change of phone mount from relative attitude and contemporaneous spin. */
final class HandsetMotion {
    private static final long WINDOW=300_000_000L, MAX_GAP=150_000_000L, TAIL=500_000_000L;
    private static final double FAST=Math.toRadians(40), MOVING=Math.toRadians(12), TWIST=Math.toRadians(25);
    private static final double TILT=Math.cos(Math.toRadians(6));
    private static final double TWIST_COS=Math.cos(Math.toRadians(10)), FAST_COS=Math.cos(Math.toRadians(1.5));

    private static final class Pose {
        final long time;
        final float[] matrix;
        Pose(long time,float[] matrix) { this.time=time; this.matrix=matrix.clone(); }
    }
    private final ArrayDeque<Pose> poses=new ArrayDeque<>();
    private long lastMotion;

    void reset() {
        poses.clear();
        lastMotion=0;
    }

    private static double dot(float[] a,float[] b,int row) {
        return (double)a[row]*b[row]+(double)a[row+1]*b[row+1]+(double)a[row+2]*b[row+2];
    }

    boolean observe(long time,float[] pose,double spin,double magnitude) {
        Pose previous=poses.peekLast();
        if (previous!=null && (time<=previous.time || time-previous.time>MAX_GAP)) reset();
        if (pose==null || pose.length!=9) poses.clear();
        else {
            while (!poses.isEmpty() && (time-poses.getFirst().time>WINDOW || poses.size()>=64))
                poses.removeFirst();
            if (!poses.isEmpty() && Double.isFinite(spin) && spin>=MOVING) {
                Pose first=poses.getFirst();
                double up=dot(first.matrix,pose,6);
                // Trace of the relative rotation works in any mount, including
                // face down. It is independent of the magnetic north offset.
                double cosine=.5*(up+dot(first.matrix,pose,0)+dot(first.matrix,pose,3)-1);
                boolean rapid=spin>=FAST && cosine<FAST_COS;
                boolean tilted=up<TILT && magnitude>=.3;
                boolean twisting=cosine<TWIST_COS && spin>TWIST;
                // Lower the continuation threshold only after observing a real
                // orientation change. Avoid admitting impulses between peaks.
                boolean unsettled=activeAt(time) && (spin>=TWIST || magnitude>=.4);
                if (rapid || tilted || twisting || unsettled) lastMotion=time;
            }
            poses.addLast(new Pose(time,pose));
        }
        return activeAt(time);
    }

    boolean activeAt(long time) { return lastMotion>0 && time>=lastMotion && time-lastMotion<TAIL; }
}
