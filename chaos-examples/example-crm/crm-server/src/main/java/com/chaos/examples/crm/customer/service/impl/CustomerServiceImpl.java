package com.chaos.examples.crm.customer.service.impl;

import com.chaos.core.exception.BizException;
import com.chaos.core.exception.CommonErrorCode;
import com.chaos.examples.crm.api.error.CrmErrorCode;
import com.chaos.examples.crm.customer.entity.CustomerEntity;
import com.chaos.examples.crm.customer.mapper.CustomerMapper;
import com.chaos.examples.crm.customer.model.dto.CreateCustomerDTO;
import com.chaos.examples.crm.customer.model.enums.CustomerStatus;
import com.chaos.examples.crm.customer.model.event.CustomerRegisteredEvent;
import com.chaos.examples.crm.customer.model.vo.CustomerVO;
import com.chaos.examples.crm.customer.service.CustomerService;
import com.chaos.security.api.auth.LoginUser;
import com.chaos.security.api.auth.LoginUserProvider;
import com.chaos.service.event.DomainEventPublisher;
import java.time.LocalDateTime;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 客户档案业务服务实现（传统四层 LAYERED 架构 ServiceImpl 层）。
 *
 * @author Michael
 * @since 1.0.0
 */
@Service
public class CustomerServiceImpl implements CustomerService {

    /**
     * 未指定等级时的默认客户等级。
     */
    private static final String LEVEL_STANDARD = "STANDARD";

    private final CustomerMapper customerMapper;

    private final LoginUserProvider loginUserProvider;

    private final DomainEventPublisher domainEventPublisher;

    public CustomerServiceImpl(
            CustomerMapper customerMapper,
            LoginUserProvider loginUserProvider,
            DomainEventPublisher domainEventPublisher) {
        this.customerMapper = customerMapper;
        this.loginUserProvider = loginUserProvider;
        this.domainEventPublisher = domainEventPublisher;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public CustomerVO createCustomer(CreateCustomerDTO dto) {
        LoginUser user = requireLoginUser();
        String normalizedLevel = (dto.level() == null || dto.level().isBlank())
                ? LEVEL_STANDARD
                : dto.level().trim().toUpperCase();

        LocalDateTime now = LocalDateTime.now();
        CustomerEntity entity = new CustomerEntity();
        entity.setTenantId(user.tenantId());
        entity.setCustomerCode(dto.customerCode().trim());
        entity.setName(dto.name().trim());
        entity.setMobile(dto.mobile().trim());
        entity.setLevel(normalizedLevel);
        entity.setStatus(CustomerStatus.ACTIVE.code());
        entity.setVersion(0L);
        entity.setCreatedBy(user.userId());
        entity.setCreatedAt(now);
        entity.setUpdatedBy(user.userId());
        entity.setUpdatedAt(now);
        entity.setDeleted(0);
        customerMapper.insert(entity);

        domainEventPublisher.publish(CustomerRegisteredEvent.of(
                entity.getId(), entity.getTenantId(), entity.getCustomerCode(), entity.getLevel()));
        return CustomerVO.fromEntity(entity);
    }

    @Override
    @Transactional(readOnly = true)
    public CustomerVO getCustomerById(Long customerId) {
        CustomerEntity entity = customerMapper.selectById(customerId);
        if (entity == null) {
            throw new BizException(CrmErrorCode.CUSTOMER_NOT_FOUND);
        }
        return CustomerVO.fromEntity(entity);
    }

    @Override
    @Transactional(readOnly = true)
    public CustomerVO getRequiredActiveCustomer(Long customerId) {
        CustomerVO customer = getCustomerById(customerId);
        if (!CustomerStatus.ACTIVE.code().equals(customer.status())) {
            throw new BizException(CrmErrorCode.CUSTOMER_FROZEN);
        }
        return customer;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void freezeCustomer(Long customerId) {
        CustomerEntity entity = customerMapper.selectById(customerId);
        if (entity == null) {
            throw new BizException(CrmErrorCode.CUSTOMER_NOT_FOUND);
        }
        entity.setStatus(CustomerStatus.FROZEN.code());
        entity.setUpdatedAt(LocalDateTime.now());
        customerMapper.updateById(entity);
    }

    private LoginUser requireLoginUser() {
        LoginUser user = loginUserProvider.currentUser()
                .orElseThrow(() -> new BizException(CommonErrorCode.UNAUTHORIZED));
        if (user.tenantId() == null || user.tenantId().isBlank()) {
            throw new BizException(CommonErrorCode.FORBIDDEN, "当前用户未绑定租户");
        }
        return user;
    }
}
