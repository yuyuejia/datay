package com.data.job;

/**
 * ETL 组件注册器。
 *
 * <p>企业模块通过 Spring Bean 注入该接口来注册组件，避免直接操作
 * {@link ComponentFactory} 的内部 Map。组件 code 默认取 {@link ComponentRegister#value()}，
 * 未声明时使用类名。</p>
 */
@FunctionalInterface
public interface ComponentRegistrar {

    /**
     * 注册一个组件实现类。
     *
     * @param componentClass 带 {@link ComponentRegister} 注解的组件类
     */
    void register(Class<? extends Component> componentClass);
}
