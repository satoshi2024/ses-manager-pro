package com.ses.leave;

import com.ses.common.exception.BusinessException;
import com.ses.dto.leave.LeaveApplyRequest;
import com.ses.service.impl.LeaveServiceImpl;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Constructor;
import java.time.LocalDate;
import java.util.Arrays;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** #591: 新規休暇申請の理由501文字は取消用でなく理由超過の文言で400になる。 */
class Issue591LeaveReasonTooLongTest {

    @Test
    void apply_理由501文字はreasonTooLongで拒否する() throws Exception {
        // validate()は依存先に触れる前に走るため、依存はnullで構築できる。
        Constructor<?> constructor = LeaveServiceImpl.class.getDeclaredConstructors()[0];
        Object[] args = Arrays.stream(constructor.getParameterTypes()).map(type -> null).toArray();
        LeaveServiceImpl service = (LeaveServiceImpl) constructor.newInstance(args);

        LeaveApplyRequest request = new LeaveApplyRequest();
        request.setLeaveType("有給");
        request.setStartDate(LocalDate.of(2026, 8, 3));
        request.setEndDate(LocalDate.of(2026, 8, 3));
        request.setReason("あ".repeat(501));

        assertThatThrownBy(() -> service.apply(request))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("error.leave.reasonTooLong")
                .extracting(ex -> ((BusinessException) ex).getCode())
                .isEqualTo(400);
    }
}
