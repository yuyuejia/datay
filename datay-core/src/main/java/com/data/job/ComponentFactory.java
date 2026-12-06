package com.data.job;

import cn.hutool.core.util.ClassUtil;
import cn.hutool.core.util.StrUtil;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * ETL 组件工厂。
 * <p>
 * 启动时自动扫描 {@code com.data.job.component} 包（含子包）下所有带有
 * {@link ComponentRegister} 注解的组件实现，并加载外部插件目录中的组件 JAR，
 * 注册组件编码到实现类的映射，同时收集组件的名称、分类、描述等元数据，
 * 供前端组件面板自动发现使用。
 */
public class ComponentFactory {

    /** 组件编码 -> 实现类全限定名。 */
    public static final Map<String, String> components = new LinkedHashMap<>();

    /** 组件编码 -> 实现类，兼容外部 JAR 插件的独立类加载器。 */
    private static final Map<String, Class<?>> componentClasses = new LinkedHashMap<>();

    /** 组件编码 -> 组件元数据。 */
    private static final Map<String, ComponentDescriptor> descriptors = new LinkedHashMap<>();

    /** 组件扫描包。 */
    private static final String COMPONENT_PACKAGE = "com.data.job.component";

    static {
        try {
            scanAndRegisterComponents();
        } catch (Exception e) {
            System.err.println("自动扫描 ETL 组件失败: " + e.getMessage());
        }
        try {
            ComponentPluginLoader.load();
        } catch (Exception e) {
            System.err.println("加载外部 ETL 组件插件失败: " + e.getMessage());
        }
    }

    /**
     * 扫描并注册带有 {@link ComponentRegister} 注解的组件（含子包）。
     */
    private static void scanAndRegisterComponents() {
        for (Class<?> clazz : ClassUtil.scanPackage(COMPONENT_PACKAGE)) {
            ComponentRegister annotation = clazz.getAnnotation(ComponentRegister.class);
            if (annotation == null || !Component.class.isAssignableFrom(clazz) || Modifier.isAbstract(clazz.getModifiers())) {
                continue;
            }
            String code = StrUtil.isBlank(annotation.value()) ? clazz.getSimpleName() : annotation.value();
            registerComponent(code, clazz, annotation);
        }
    }

    /**
     * 注册组件实现类，同时生成组件元数据。
     *
     * @param code       组件编码
     * @param clazz      组件实现类
     * @param annotation 组件注册注解
     */
    public static synchronized void registerComponent(String code, Class<?> clazz, ComponentRegister annotation) {
        registerComponent(code, clazz, annotation, "builtin");
    }

    /**
     * 注册组件实现类，并标记来源。
     *
     * @param code       组件编码
     * @param clazz      组件实现类
     * @param annotation 组件注册注解
     * @param source     来源：builtin / plugin / enterprise
     */
    public static synchronized void registerComponent(String code, Class<?> clazz, ComponentRegister annotation, String source) {
        String name = StrUtil.isBlank(annotation.name()) ? code : annotation.name();
        String actualSource = StrUtil.isBlank(source) ? "builtin" : source;
        ComponentDescriptor existing = descriptors.get(code);
        if (existing != null && !"builtin".equalsIgnoreCase(actualSource) && !actualSource.equalsIgnoreCase(existing.getSource())) {
            throw new IllegalStateException(
                "ETL 组件编码 " + code + " 已由 " + existing.getSource() + " 注册，拒绝重复注册来源 " + actualSource
            );
        }
        componentClasses.put(code, clazz);
        components.put(code, clazz.getName());
        ComponentDescriptor descriptor = new ComponentDescriptor(
            code,
            name,
            annotation.group(),
            annotation.desc(),
            clazz.getName(),
            annotation.order(),
            ComponentMetadataExtractor.extract(clazz)
        );
        descriptor.setSource(actualSource);
        descriptors.put(code, descriptor);
    }

    /**
     * 注册企业/插件组件，自动读取 {@link ComponentRegister} 元数据。
     *
     * @param componentClass 组件实现类
     */
    public static synchronized void registerExternal(Class<? extends Component> componentClass) {
        if (componentClass == null) {
            throw new IllegalArgumentException("组件类不能为空");
        }
        ComponentRegister annotation = componentClass.getAnnotation(ComponentRegister.class);
        if (annotation == null) {
            throw new IllegalArgumentException("组件类缺少 @ComponentRegister: " + componentClass.getName());
        }
        String code = StrUtil.isBlank(annotation.value()) ? componentClass.getSimpleName() : annotation.value();
        registerComponent(code, componentClass, annotation, "enterprise");
    }

    /**
     * 返回组件注册器，供企业模块通过 Bean 注入使用。
     */
    public static ComponentRegistrar registrar() {
        return ComponentFactory::registerExternal;
    }

    /**
     * 添加组件注册方法，允许运行时手动注册组件。
     */
    public static synchronized void registerComponent(String componentName, String className) {
        components.put(componentName, className);
        try {
            Class<?> clazz = Class.forName(className);
            ComponentRegister annotation = clazz.getAnnotation(ComponentRegister.class);
            if (annotation != null) {
                registerComponent(componentName, clazz, annotation);
            } else {
                componentClasses.put(componentName, clazz);
            }
        } catch (ClassNotFoundException e) {
            System.err.println("组件类不存在: " + className);
        }
    }

    /**
     * 获取所有自动发现的组件元数据，按分组及排序值排列。
     *
     * @return 组件元数据列表
     */
    public static List<ComponentDescriptor> listDescriptors() {
        List<ComponentDescriptor> list = new ArrayList<>(descriptors.values());
        list.sort(Comparator.comparing(ComponentDescriptor::getGroup).thenComparingInt(ComponentDescriptor::getOrder));
        return list;
    }

    /**
     * 获取指定编码的组件元数据。
     *
     * @param code 组件编码
     * @return 组件元数据，不存在时返回 {@code null}
     */
    public static ComponentDescriptor getDescriptor(String code) {
        return descriptors.get(code);
    }

    /**
     * 获取指定编码组件的配置字段元数据。
     *
     * @param code 组件编码
     * @return 字段元数据列表，组件不存在或未声明字段时返回空列表
     */
    public static List<ComponentFieldDescriptor> getFields(String code) {
        ComponentDescriptor descriptor = descriptors.get(code);
        return descriptor == null ? new ArrayList<>() : descriptor.getFields();
    }

    // 新增支持直接传递类名和参数的构造方法
    public static Component create(String className, Map<String, Object> params) {
        try {
            Class<?> clazz = componentClasses.get(className);
            if (clazz == null) {
                String fullClassName = components.get(className);
                if (StrUtil.isBlank(fullClassName)) {
                    throw new IllegalArgumentException("未注册的组件: " + className);
                }
                clazz = Class.forName(fullClassName);
            }
            Component instance = (Component) clazz.getDeclaredConstructor().newInstance();

            // 使用Hutool进行Bean注入
            cn.hutool.core.bean.BeanUtil.fillBeanWithMapIgnoreCase(params, instance, true);

            return instance;
        } catch (Exception e) {
            throw new RuntimeException("组件初始化失败: " + className, e);
        }
    }
}
