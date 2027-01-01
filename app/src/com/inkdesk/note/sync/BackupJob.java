package com.inkdesk.note.sync;

import android.app.job.JobParameters;
import android.app.job.JobService;

public class BackupJob extends JobService {
    @Override
    public boolean onStartJob(JobParameters p) {
        new Thread(() -> {
            boolean ok = p.getJobId() == Backup.JOB_LOCAL ? Backup.runLocal(this) : Backup.runAuto(this);
            jobFinished(p, !ok);
        }, "backup").start();
        return true;
    }

    /** Network lost or time used up. The engine saves its progress after every note, so a retry simply continues. */
    @Override
    public boolean onStopJob(JobParameters p) { return true; }
}
