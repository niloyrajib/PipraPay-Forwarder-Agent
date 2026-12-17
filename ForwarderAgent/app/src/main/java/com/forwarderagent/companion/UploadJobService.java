package com.forwarderagent.companion;

import android.app.job.JobParameters;
import android.app.job.JobService;
import android.content.Context;

public class UploadJobService extends JobService {

    @Override
    public boolean onStartJob(final JobParameters params) {
        final Context app = getApplicationContext();
        new Thread(new Runnable() {
            @Override
            public void run() {
                int left = 0;
                try {
                    if (params.getJobId() == Jobs.ID_PERIODIC) {
                        InboxScanner.scan(app);
                    }
                    if (Prefs.autoForward(app)) {
                        left = Uploader.flush(app);
                    }
                } catch (Throwable t) {
                    left = 1;
                }
                jobFinished(params, Prefs.autoForward(app) && left > 0 && !Prefs.authFailed(app));
            }
        }, "uploader").start();
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        return true;
    }
}
