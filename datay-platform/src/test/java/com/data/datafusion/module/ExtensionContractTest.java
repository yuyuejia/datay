package com.data.datafusion.module;

import static org.assertj.core.api.Assertions.assertThat;

import com.data.datasource.DataSourceConnection;
import com.data.datasource.DataSourceProvider;
import com.data.datasource.DataSourceProviderFactory;
import com.data.datasource.DataSourceTypeDescriptor;
import com.data.datafusion.extension.DataYModule;
import com.data.datafusion.extension.Edition;
import com.data.job.Component;
import com.data.job.ComponentDescriptor;
import com.data.job.ComponentFactory;
import com.data.job.ComponentRegister;
import com.data.job.DatasourceInfo;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * 扩展契约冒烟测试：外部数据源、外部 ETL 组件、模块与特性门。
 */
class ExtensionContractTest {

    @Test
    void externalDataSourceCanBeRegistered() {
        DataSourceProvider provider = new TestDataSourceProvider();
        DataSourceProviderFactory.register(provider, "test");

        assertThat(DataSourceProviderFactory.hasType("CONTRACT_TEST")).isTrue();
        assertThat(DataSourceProviderFactory.provider("contract_test")).isSameAs(provider);
        assertThat(DataSourceProviderFactory.sourceOf(provider)).isEqualTo("test");
    }

    @Test
    void externalEtlComponentCanBeRegistered() {
        ComponentFactory.registerExternal(TestEtlComponent.class);

        ComponentDescriptor descriptor = ComponentFactory.getDescriptor("TestEtlComponent");
        assertThat(descriptor).isNotNull();
        assertThat(descriptor.getSource()).isEqualTo("enterprise");
    }

    @Test
    void communityModuleRegistryExposesCommunityEdition() {
        ModuleRegistry registry = new ModuleRegistry(List.of(new TestModule()), new CommunityFeatureGate());

        assertThat(registry.featureGate().edition()).isEqualTo("COMMUNITY");
        assertThat(registry.moduleIds()).containsExactly("test-module");
        assertThat(registry.diagnostics()).containsEntry("edition", "COMMUNITY");
        assertThat(registry.featureGate().isEnabled("community.test")).isTrue();
        assertThat(registry.featureGate().isEnabled("enterprise.test")).isFalse();
    }

    private static class TestDataSourceProvider implements DataSourceProvider {

        @Override
        public String providerId() {
            return "contract-test";
        }

        @Override
        public List<DataSourceTypeDescriptor> descriptors() {
            return List.of(new DataSourceTypeDescriptor().setType("CONTRACT_TEST").setDisplayName("Contract Test"));
        }

        @Override
        public boolean supports(String type) {
            return "CONTRACT_TEST".equalsIgnoreCase(type);
        }

        @Override
        public DataSourceConnection connect(DatasourceInfo info) {
            throw new UnsupportedOperationException("test provider");
        }

        @Override
        public String source() {
            return "test";
        }
    }

    @ComponentRegister(value = "TestEtlComponent", name = "Test ETL", group = "Test")
    private static class TestEtlComponent extends Component {

        @Override
        public void execute() {
            // no-op
        }
    }

    private static class TestModule implements DataYModule {

        @Override
        public String id() {
            return "test-module";
        }

        @Override
        public String name() {
            return "Test Module";
        }

        @Override
        public String version() {
            return "1.0.0";
        }

        @Override
        public Edition minimumEdition() {
            return Edition.COMMUNITY;
        }

        @Override
        public List<String> features() {
            return List.of("community.test");
        }
    }
}
