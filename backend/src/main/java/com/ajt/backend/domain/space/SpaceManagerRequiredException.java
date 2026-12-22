package com.ajt.backend.domain.space;

import com.ajt.backend.global.error.BusinessException;
import com.ajt.backend.global.error.ErrorCode;
import com.ajt.backend.global.error.SpaceNeedingManagerResponse;
import java.util.List;
import java.util.stream.Collectors;

/**
 * 하려던 일을 하면 승인을 기다리는 자료가 있는 공간에 승인할 관리자가 남지 않아 막았습니다.
 *
 * <p>그런 공간을 모두 응답에 싣는다. 화면은 그 공간에 다른 관리자를 정하게 한 뒤 같은 일을 다시 한다.
 */
public class SpaceManagerRequiredException extends BusinessException {

    private final List<SpaceNeedingManagerResponse> spacesNeedingManager;

    public SpaceManagerRequiredException(List<SpaceNeedingManagerResponse> spacesNeedingManager) {
        super(ErrorCode.SPACE_MANAGER_REQUIRED, messageFor(spacesNeedingManager));
        this.spacesNeedingManager = List.copyOf(spacesNeedingManager);
    }

    public List<SpaceNeedingManagerResponse> spacesNeedingManager() {
        return spacesNeedingManager;
    }

    private static String messageFor(List<SpaceNeedingManagerResponse> spaces) {
        String where = spaces.stream()
                .map(space -> "「%s」 %d건".formatted(space.name(), space.pendingCount()))
                .collect(Collectors.joining(", "));
        return "승인을 기다리는 자료가 있는데 이대로면 승인할 관리자가 남지 않습니다(" + where + "). "
                + "그 자료를 먼저 처리하거나 다른 관리자를 정한 뒤 다시 해 주세요.";
    }
}
