package com.commercefoundry.domainlayer.notification.application.port.out;

import com.commercefoundry.security.principal.AdminPermission;
import java.util.List;

public interface NotificationRecipientPort {
    default List<Long> findAllActiveAdminIds() {
        return findAllActiveAdminIds(null);
    }

    List<Long> findAllActiveAdminIds(AdminPermission authority);
}
