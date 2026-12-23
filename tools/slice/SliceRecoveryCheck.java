package com.aznixl.videowall;

// Standalone regression check: compile alongside SliceRecovery.java and run with java -ea.
public final class SliceRecoveryCheck {
    public static void main(String[] args) {
        SliceRecovery s = new SliceRecovery();
        long now = 100;
        long[] waits = {750, 2250, 5500};
        for (long delay : waits) {
            s.fail(now, now == 100 ? 10000 : 0, true, true);
            assert !s.pending(now + delay - 1);
            assert s.pending(now + delay);
            assert s.trySync && s.target == 10000;
            s.begin();
            now += delay + 100;
        }
        s.fail(now, 0, true, true);
        assert s.due == 0 && !s.pending(now + 60000);
        s.userSeek(10000, now);
        assert s.due == 0;
        s.userSeek(22000, now);
        assert s.target == 22000 && s.attempts == 0 && s.pending(now);
        s.begin();
        for (int i = 0; i < 20; i++) assert !s.healthy(now + 250*i, 22000 + 250*i, true);
        assert !s.healthy(now + 5000, 27000, false);
        now += 5250;
        for (int i = 0; i < 24; i++) assert !s.healthy(now + 250*i, 27000, true);
        now += 6000;
        for (int i = 0; i < 20; i++) assert !s.healthy(now + 250*i, 27500 + 250*i, true);
        assert s.attempts == 1;
        assert s.healthy(now + 5000, 32500, true) && s.attempts == 0;
        s.fail(now + 6000, 33500, true, false);
        assert s.target == 33500 && s.pending(now + 6750);
        s.begin();
        s.fail(now + 7000, 0, false, false);
        s.userSeek(46000, now + 8000);
        assert !s.pending(now + 50000);
        s.manual(now + 9000);
        assert s.pending(now + 9000) && s.target == 46000;
        s.begin();
        for (int i = 0; i < 100; i++) assert !s.stalled(1 + i*250, 46000 + i, true);
        s.resetSample();
        assert !s.stalled(1, 47000, true);
        assert !s.stalled(2250, 47000, true);
        assert s.stalled(2251, 47000, true);
        s.resetSample();
        assert !s.stalled(3000, 47000, false);
        assert !s.stalled(11999, 47000, false);
        assert s.stalled(12000, 47000, false);
        SliceRecovery[] wall = new SliceRecovery[9];
        for (int i=0; i<9; i++) {
            wall[i] = new SliceRecovery();
            wall[i].fail(1, i*100L, true, true);
        }
        for (int j=0; j<9; j++) {
            int i = SliceRecovery.next(wall, (6+j)%9, 751+j*1200L);
            assert i == (6+j)%9;
            wall[i].begin();
            wall[i].fail(752+j*1200L,0,true,true);
        }
        assert SliceRecovery.next(wall,6,20000)==6;
        for (long len : new long[]{1000, 830254, 830255, 10000000}) {
            long previous=-1;
            for (int p=0; p<=10000; p++) {
                long pos=SliceRecovery.relative(len,p);
                assert pos>=0 && pos<=len-200 && pos>=previous;
                previous=pos;
            }
        }
        System.out.println("PASS: retry caps, new seek, stable recovery, manual retry, stalls, fairness, slice bounds");
    }
}
