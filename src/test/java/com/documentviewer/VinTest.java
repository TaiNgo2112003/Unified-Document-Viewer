package com.documentviewer;

import com.documentviewer.domain.Vin;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class VinTest {
    @ParameterizedTest
    @CsvSource({
            "TEST1234567890123, TEST1234567890123",
            "'  test1234567890123  ', TEST1234567890123",
            "aHjNpRz1234567890, AHJNPRZ1234567890"
    })
    void acceptsAsciiVinAndNormalizesCaseAndWhitespace(String input, String expected) {
        assertThat(Vin.normalize(input)).isEqualTo(expected);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "",
            "   ",
            "TEST123456789012",
            "TEST12345678901234",
            "IEST1234567890123",
            "OEST1234567890123",
            "QEST1234567890123",
            "TEST12345678901 3",
            "TÉST1234567890123",
            "TEST123456789012!"
    })
    void rejectsInvalidVin(String invalid) {
        assertThatThrownBy(() -> Vin.normalize(invalid))
                .isInstanceOf(Vin.InvalidVinException.class)
                .hasMessage("VIN must contain 17 valid characters.");
    }
}
