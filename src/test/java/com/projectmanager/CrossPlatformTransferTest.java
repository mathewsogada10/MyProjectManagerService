package com.projectmanager;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.projectmanager.models.DomainRecord;
import com.projectmanager.models.EntityKind;
import com.projectmanager.models.Snapshot;
import com.projectmanager.services.TransferCodec;
import com.projectmanager.utilities.JsonCodec;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import static org.assertj.core.api.Assertions.assertThat;

@EnabledIfSystemProperty(named = "androidFixtures", matches = ".+")
class CrossPlatformTransferTest {
    @Test
    void androidOriginFilesDecodeAndRoundTripThroughBothBackendCodecs() throws Exception {
        ObjectMapper mapper = new ObjectMapper().findAndRegisterModules().disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        TransferCodec codec = new TransferCodec(mapper, new JsonCodec(mapper), Clock.systemUTC());
        Path directory = Path.of(System.getProperty("androidFixtures"));
        Snapshot csv = codec.decode(Files.readAllBytes(directory.resolve("android.zip")));
        Snapshot sqlite = codec.decode(Files.readAllBytes(directory.resolve("android.sqlite")));
        assertThat(csv.workspace()).isEqualTo(sqlite.workspace());
        assertThat(index(csv, mapper)).isNotEmpty().isEqualTo(index(sqlite, mapper));
        for (Snapshot nativeExport : new Snapshot[]{csv, sqlite}) {
            for (String format : new String[]{"csv", "sqlite"}) {
                Snapshot result = codec.decode(codec.encode(nativeExport, format));
                assertThat(result.workspace()).isEqualTo(nativeExport.workspace());
                assertThat(index(result, mapper)).isEqualTo(index(nativeExport, mapper));
            }
        }
    }

    private Map<String, JsonNode> index(Snapshot snapshot, ObjectMapper mapper) {
        Map<String, JsonNode> records = new LinkedHashMap<>();
        for (DomainRecord record : snapshot.records()) {
            records.put(EntityKind.of(record) + ":" + record.recordId(), mapper.valueToTree(record));
        }
        return records;
    }
}
