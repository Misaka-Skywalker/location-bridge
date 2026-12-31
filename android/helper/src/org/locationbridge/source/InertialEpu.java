package org.locationbridge.source;

/**
 * Indicative horizontal error in metres for telemetry. The selection and
 * recovery rules use their own conservative budget in DeadReckoning.
 */
final class InertialEpu {
    static final String MODEL="imu_epochs_v1";
    // Heuristic scales for residual bias (m/s²) and acceleration noise over
    // one second (m/s²). No containment probability has been established.
    private static final double BIAS=.06, NOISE=.15;
    private static final double MANEUVER_SECONDS=6;

    private double accuracy,speedError,initialManeuver,movingSeconds;
    private double biasVelocity,biasPosition;
    private double velocityVariance,covariance,positionVariance;
    private boolean stationaryGps;

    void reset(double accuracy,double speedError,double initialManeuver,boolean stationaryGps) {
        this.accuracy=accuracy;
        this.speedError=speedError;
        this.initialManeuver=initialManeuver;
        this.stationaryGps=stationaryGps;
        movingSeconds=biasVelocity=biasPosition=0;
        velocityVariance=covariance=positionVariance=0;
    }

    void advance(double dt,double scale,InitialRestHold rest,boolean quiet) {
        // The user declares zero initial speed. Account for motion too small
        // to release the hold, and propagate its velocity error after launch.
        double bias,noise;
        if (rest.holding()) {
            bias=rest.residualAcceleration();
            noise=rest.restNoise()*scale;
        } else {
            movingSeconds+=dt;
            // A confirmed GPS stop still carries the initial velocity error.
            // Once motion starts, quiet cruise must not restore this state.
            stationaryGps=stationaryGps && quiet && dt<=.125;
            bias=stationaryGps ? .007 : BIAS*scale;
            noise=(stationaryGps ? .025 : NOISE)*scale;
        }
        biasPosition+=dt*(biasVelocity+.5*dt*bias);
        biasVelocity+=dt*bias;
        // Propagate the position/velocity covariance for this interval only.
        // A later sensor downgrade must never rescale the entire trajectory.
        double addedVariance=noise*noise*dt;
        positionVariance+=dt*(2*covariance+dt*(velocityVariance+addedVariance/3));
        covariance+=dt*(velocityVariance+.5*addedVariance);
        velocityVariance+=addedVariance;
    }

    double meters(double inferredDisplacement,double coastExposure) {
        // A maneuver already underway at loss may continue or stop. Bound
        // the duration of that acceleration, then carry the velocity error.
        double span=Math.min(movingSeconds,MANEUVER_SECONDS);
        double maneuver=initialManeuver*span*(movingSeconds-.5*span);
        double turn=Math.max(maneuver,.25*inferredDisplacement);
        double velocity=speedError*movingSeconds;
        // coastExposure is the displacement for 1 m/s² of unobserved force.
        return Math.sqrt(accuracy*accuracy+velocity*velocity+biasPosition*biasPosition
                +positionVariance+turn*turn+coastExposure*coastExposure);
    }
}
