package com.trupass.core.domain.trip.event;

/**
 * 곧 떠나는 여행을 알릴 때가 됐다. 알렸다고 적는 트랜잭션 안에서 동기로 발행한다. 받는 쪽은 알림이나 보낼 메일을 적어 두기만 한다.
 *
 * @param title 여행 이름(예: 도쿄 3박 4일)
 */
public record DepartureReminderEvent(Long checkoutId, Long userId, String title, Timing timing) {

  public enum Timing {
    /** 출발 일주일 전. 그날 서버가 멈춰 있었으면 닷새 전까지 늦게라도 보낸다. */
    WITHIN_WEEK(7, 5),
    /** 출발 하루 전. */
    TOMORROW(1, 1);

    private final int firstDay;
    private final int lastDay;

    Timing(int firstDay, int lastDay) {
      this.firstDay = firstDay;
      this.lastDay = lastDay;
    }

    /** 출발 며칠 전부터 알리는가. */
    public int firstDay() {
      return firstDay;
    }

    /** 출발 며칠 전까지 알리는가. */
    public int lastDay() {
      return lastDay;
    }
  }
}
