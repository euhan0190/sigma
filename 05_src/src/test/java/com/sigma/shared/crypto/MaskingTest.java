package com.sigma.shared.crypto;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class MaskingTest {

  @ParameterizedTest
  @CsvSource({
    "010-1234-5678, 010-****-5678",
    "01012345678,   010-****-5678",
    "011-123-4567,  011-***-4567",
    "1234567,       ****"
  })
  void masksPhone(String input, String expected) {
    assertThat(Masking.phone(input)).isEqualTo(expected);
  }

  @ParameterizedTest
  @CsvSource({"김민준, 김*준", "이준, 이*", "남궁민수, 남**수", "김, *"})
  void masksName(String input, String expected) {
    assertThat(Masking.name(input)).isEqualTo(expected);
  }

  @Test
  void extractsLast4AndMasksBirthDate() {
    assertThat(Masking.phoneLast4("010-1234-5678")).isEqualTo("5678");
    assertThat(Masking.birthDate(LocalDate.of(2012, 5, 17))).isEqualTo("2012-**-**");
    assertThat(Masking.phone(null)).isNull();
  }
}
