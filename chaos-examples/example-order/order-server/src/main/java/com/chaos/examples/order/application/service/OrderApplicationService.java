package com.chaos.examples.order.application.service;

import com.chaos.core.exception.BizException;
import com.chaos.core.exception.CommonErrorCode;
import com.chaos.core.result.PageResult;
import com.chaos.examples.order.application.command.CreateOrderCommand;
import com.chaos.examples.order.application.port.OrderQueryRepository;
import com.chaos.examples.order.application.query.OrderPageQuery;
import com.chaos.examples.order.application.result.OrderResult;
import com.chaos.examples.order.domain.model.Order;
import com.chaos.examples.order.domain.repository.OrderRepository;
import com.chaos.security.annotation.DataScope;
import com.chaos.security.api.auth.LoginUser;
import com.chaos.security.api.auth.LoginUserProvider;
import com.chaos.service.event.OutboxIntegrationEventRelay;
import com.chaos.service.transaction.TransactionExecutor;
import org.springframework.stereotype.Service;

/**
 * 订单应用服务。
 *
 * <p>演示 DDD 应用层职责：数据权限注解、事务边界、调用聚合根，并通过 {@link OutboxIntegrationEventRelay}
 * 在同一事务内发布领域事件：进程内订阅者在提交后收到领域事件，注册了转换器的事件同时转换为集成事件写入 outbox。
 * 应用服务不拼装消息体、不感知主题。
 * 接口鉴权已在入口层 {@code OrderController} 的 {@code @RequireAccess} 统一收口。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@Service
public class OrderApplicationService {

    private final OrderRepository orderRepository;

    private final OrderQueryRepository orderQueryRepository;

    private final OutboxIntegrationEventRelay outboxIntegrationEventRelay;

    private final TransactionExecutor transactionExecutor;

    private final LoginUserProvider loginUserProvider;

    /**
     * 创建订单应用服务。
     *
     * @param orderRepository 订单聚合仓储（写模型）
     * @param orderQueryRepository 订单查询端口（读模型）
     * @param outboxIntegrationEventRelay 领域事件与 outbox 集成事件中继器
     * @param transactionExecutor 编程式事务执行器
     * @param loginUserProvider 当前登录用户提供者
     */
    public OrderApplicationService(
            OrderRepository orderRepository,
            OrderQueryRepository orderQueryRepository,
            OutboxIntegrationEventRelay outboxIntegrationEventRelay,
            TransactionExecutor transactionExecutor,
            LoginUserProvider loginUserProvider) {
        this.orderRepository = orderRepository;
        this.orderQueryRepository = orderQueryRepository;
        this.outboxIntegrationEventRelay = outboxIntegrationEventRelay;
        this.transactionExecutor = transactionExecutor;
        this.loginUserProvider = loginUserProvider;
    }

    /**
     * 分页查询订单，按数据权限 order 过滤。
     */
    @DataScope("order")
    public PageResult<OrderResult> pageOrders(OrderPageQuery query) {
        return orderQueryRepository.pageOrders(query);
    }

    /**
     * 按订单编号查询订单摘要。
     */
    @DataScope("order")
    public OrderResult getByOrderNo(String orderNo) {
        return orderQueryRepository.findByOrderNo(orderNo)
                .orElseThrow(() -> new BizException(CommonErrorCode.NOT_FOUND, "订单不存在: " + orderNo));
    }

    /**
     * 创建当前登录用户所属租户的订单。
     *
     * <p>租户取自认证结果（JWT claim），而不是客户端请求头，避免伪造 X-Tenant-Id 跨租户写入。</p>
     */
    public OrderResult createOrder(CreateOrderCommand command) {
        LoginUser user = loginUserProvider.currentUser()
                .orElseThrow(() -> new BizException(CommonErrorCode.UNAUTHORIZED));
        if (user.tenantId() == null || user.tenantId().isBlank()) {
            throw new BizException(CommonErrorCode.FORBIDDEN, "当前用户未绑定租户");
        }
        String effectiveBuyerId = (command.buyerId() == null || command.buyerId().isBlank())
                ? user.userId()
                : command.buyerId();
        if (!user.userId().equals(effectiveBuyerId) && !user.roles().contains("admin")) {
            throw new BizException(CommonErrorCode.FORBIDDEN, "非管理员不可为其他买家创建订单");
        }
        return transactionExecutor.execute(() -> {
            Order order = Order.create(command.orderNo(), user.tenantId(), effectiveBuyerId, command.amount());
            Order saved = orderRepository.save(order);
            outboxIntegrationEventRelay.relay(saved);
            return OrderResult.from(saved);
        });
    }

    /**
     * 支付订单，状态流转由聚合根 {@link Order#pay()} 内聚保障。
     */
    public OrderResult payOrder(Long orderId) {
        LoginUser user = requireTenantUser();
        return transactionExecutor.execute(() -> {
            Order order = loadTenantOrder(orderId, user);
            order.pay();
            Order saved = orderRepository.save(order);
            outboxIntegrationEventRelay.relay(saved);
            return OrderResult.from(saved);
        });
    }

    /**
     * 取消订单，状态流转由聚合根 {@link Order#cancel()} 内聚保障。
     */
    public OrderResult cancelOrder(Long orderId) {
        LoginUser user = requireTenantUser();
        return transactionExecutor.execute(() -> {
            Order order = loadTenantOrder(orderId, user);
            order.cancel();
            Order saved = orderRepository.save(order);
            outboxIntegrationEventRelay.relay(saved);
            return OrderResult.from(saved);
        });
    }

    private LoginUser requireTenantUser() {
        LoginUser user = loginUserProvider.currentUser()
                .orElseThrow(() -> new BizException(CommonErrorCode.UNAUTHORIZED));
        if (user.tenantId() == null || user.tenantId().isBlank()) {
            throw new BizException(CommonErrorCode.FORBIDDEN, "当前用户未绑定租户");
        }
        return user;
    }

    private Order loadTenantOrder(Long orderId, LoginUser user) {
        Order order = orderRepository.findById(orderId)
                .orElseThrow(() -> new BizException(CommonErrorCode.NOT_FOUND, "订单不存在: " + orderId));
        if (!user.tenantId().equals(order.tenantId())) {
            throw new BizException(CommonErrorCode.FORBIDDEN, "禁止跨租户操作订单");
        }
        if (!user.userId().equals(order.buyerId()) && !user.roles().contains("admin")) {
            throw new BizException(CommonErrorCode.FORBIDDEN, "无权操作他人订单");
        }
        return order;
    }
}
