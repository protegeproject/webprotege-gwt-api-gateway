package edu.stanford.protege.webprotege.gateway;

import org.junit.jupiter.api.extension.*;
import org.slf4j.*;
import org.testcontainers.containers.MinIOContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Matthew Horridge
 * Stanford Center for Biomedical Informatics Research
 * 2024-06-12
 */
public class MinioTestExtension  implements BeforeAllCallback, AfterAllCallback {

    private static Logger logger = LoggerFactory.getLogger(MinioTestExtension.class);

    private MinIOContainer container;

    @Override
    public void beforeAll(ExtensionContext extensionContext) throws Exception {
        container = new MinIOContainer(DockerImageName.parse("pgsty/minio:RELEASE.2026-08-04T00-00-00Z")
                                                       .asCompatibleSubstituteFor("minio/minio"));
        container.start();

        var mappedHttpPort = container.getMappedPort(9000);
        logger.info("MinIO port 9000 is mapped to {}", mappedHttpPort);
        System.setProperty("webprotege.minio.endPoint", "http://localhost:" + mappedHttpPort);
    }

    @Override
    public void afterAll(ExtensionContext extensionContext) throws Exception {
        if(container != null) {
            container.stop();
        }
    }
}
