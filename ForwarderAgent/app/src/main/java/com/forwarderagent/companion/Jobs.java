package com.forwarderagent.companion;

import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Context;

/** Background scheduling: retry when the network returns, plus a 15-minute safety-net sweep. */
final class Jobs {

    static final int ID_RETRY = 1;
    static final int ID_PERIODIC = 2;

    private Jobs() {}

    /** Upload whatever is pending as soon as there is a connection (with backoff on failure). */
    static void scheduleRetry(Context c) {
        JobScheduler js = (JobScheduler) c.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        if (js == null) return;
        JobInfo info = new JobInfo.Builder(ID_RETRY, new ComponentName(c, UploadJobService.class))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setMinimumLatency(15000)
                .setBackoffCriteria(30000, JobInfo.BACKOFF_POLICY_LINEAR)
                .setPersisted(true)
                .build();
        js.schedule(info);
    }

    /** Every ~15 min: pick up messages the broadcast missed (app killed, SMS filtered) and flush. */
    static void ensurePeriodic(Context c) {
        JobScheduler js = (JobScheduler) c.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        if (js == null) return;
        if (js.getPendingJob(ID_PERIODIC) != null) return;
        JobInfo info = new JobInfo.Builder(ID_PERIODIC, new ComponentName(c, UploadJobService.class))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPeriodic(15L * 60 * 1000)
                .setPersisted(true)
                .build();
        js.schedule(info);
    }

    static void cancelAll(Context c) {
        JobScheduler js = (JobScheduler) c.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        if (js != null) js.cancelAll();
    }
}
