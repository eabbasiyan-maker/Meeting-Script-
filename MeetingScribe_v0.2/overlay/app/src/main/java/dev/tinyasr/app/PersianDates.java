package dev.tinyasr.app;

import android.os.Build;
import android.icu.util.PersianCalendar;
import java.util.Calendar;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

/** Gregorian epoch timestamps retained in storage; Jalali is for display only. */
final class PersianDates {
    private PersianDates() {}

    static String display(long epochMillis) {
        Calendar local = Calendar.getInstance(TimeZone.getTimeZone("Asia/Tehran"), Locale.US);
        local.setTimeInMillis(epochMillis);
        int y, m, d;
        if (Build.VERSION.SDK_INT >= 24) {
            PersianCalendar p = new PersianCalendar(android.icu.util.TimeZone.getTimeZone("Asia/Tehran"));
            p.setTimeInMillis(epochMillis);
            y = p.get(PersianCalendar.YEAR);
            m = p.get(PersianCalendar.MONTH) + 1;
            d = p.get(PersianCalendar.DAY_OF_MONTH);
        } else {
            int[] jalali = gregorianToJalali(local.get(Calendar.YEAR),
                    local.get(Calendar.MONTH) + 1, local.get(Calendar.DAY_OF_MONTH));
            y = jalali[0]; m = jalali[1]; d = jalali[2];
        }
        return String.format(Locale.US, "%04d/%02d/%02d %02d:%02d", y,m,d,
                local.get(Calendar.HOUR_OF_DAY),local.get(Calendar.MINUTE));
    }

    // Integer conversion for Android 23 where android.icu.PersianCalendar is unavailable.
    private static int[] gregorianToJalali(int gy,int gm,int gd) {
        int[] gdm = {0,31,59,90,120,151,181,212,243,273,304,334};
        int jy = gy <= 1600 ? 0 : 979;
        gy -= gy <= 1600 ? 621 : 1600;
        int gy2 = gm > 2 ? gy+1 : gy;
        int days = 365*gy + (gy2+3)/4 - (gy2+99)/100 + (gy2+399)/400
                - 80 + gd + gdm[gm-1];
        jy += 33*(days/12053);
        days %= 12053;
        jy += 4*(days/1461);
        days %= 1461;
        if (days > 365) {
            jy += (days-1)/365;
            days = (days-1)%365;
        }
        int jm,jd;
        if (days < 186) {jm=1+days/31;jd=1+days%31;}
        else {jm=7+(days-186)/30;jd=1+(days-186)%30;}
        return new int[]{jy,jm,jd};
    }
}
