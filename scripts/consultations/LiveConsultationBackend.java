import com.dfoi.drfamilyoi.DrfamilyoiBackendApplication;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.boot.SpringApplication;

/** Live-test launcher: real application; suppress unrelated scheduled report cleanup only in this process. */
public class LiveConsultationBackend {
    public static void main(String[] args) {
        SpringApplication app = new SpringApplication(DrfamilyoiBackendApplication.class);
        app.addInitializers(context -> context.addBeanFactoryPostProcessor(factory -> {
            BeanDefinitionRegistry registry = (BeanDefinitionRegistry) factory;
            String scheduler = "org.springframework.context.annotation.internalScheduledAnnotationProcessor";
            if (registry.containsBeanDefinition(scheduler)) registry.removeBeanDefinition(scheduler);
        }));
        var context = app.run(args);
        var eligibility = context.getBean(com.dfoi.drfamilyoi.consultation.ConsultationEligibility.class);
        String state = "{\"pid\":" + ProcessHandle.current().pid()
                + ",\"profiles\":\"" + String.join(",", context.getEnvironment().getActiveProfiles())
                + "\",\"eligibility\":\"" + eligibility.check(java.util.UUID.randomUUID()) + "\"}";
        try {
            java.nio.file.Files.writeString(java.nio.file.Path.of("target/live-test-state.json"), state);
        } catch (java.io.IOException e) { context.close(); throw new IllegalStateException("Cannot write test readiness", e); }
    }
}
