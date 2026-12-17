package cz.propertytracker.source.common;

import static org.assertj.core.api.Assertions.assertThat;

import cz.propertytracker.source.ListingSummary;
import cz.propertytracker.source.Price;
import java.util.List;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Unit tests of the helpers in {@code cz.propertytracker.source.common}. */
class SourceCommonTest {

  @Nested
  class TextNormalizerTest {

    @Test
    void stripsZeroWidthAndNormalisesSpaces() {
      assertThat(TextNormalizer.normalize("  Ost‍rava  –\tPoruba \n"))
          .isEqualTo("Ostrava – Poruba");
      assertThat(TextNormalizer.normalize("54 m²")).isEqualTo("54 m²");
      assertThat(TextNormalizer.normalize("1 010 000")).isEqualTo("1 010 000");
      assertThat(TextNormalizer.normalize("﻿a­b")).isEqualTo("ab");
    }

    @Test
    void nullAndBlank() {
      assertThat(TextNormalizer.normalize(null)).isNull();
      assertThat(TextNormalizer.normalize("   ")).isEmpty();
      assertThat(TextNormalizer.normalizeToNull("  ‍ ")).isNull();
      assertThat(TextNormalizer.normalizeToNull(" x ")).isEqualTo("x");
    }

    @Test
    void multilineKeepsParagraphs() {
      String text = "  První  řádek  \r\n\r\n\r\n\r\nDruhý‍  řádek\nTřetí \n\n";
      assertThat(TextNormalizer.normalizeMultiline(text))
          .isEqualTo("První řádek\n\nDruhý řádek\nTřetí");
      assertThat(TextNormalizer.normalizeMultiline(" \n \n")).isNull();
      assertThat(TextNormalizer.normalizeMultiline(null)).isNull();
    }
  }

  @Nested
  class PriceParserTest {

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = {
          "4 510 000 Kč|4510000",
          "4 520 000 Kč|4520000",
          "3.210.000,- Kč|3210000",
          "Cena: 2 499 000 Kč + 3 % provize|2499000",
          "2 010 000 CZK|2010000",
          "860000|860000",
          "1,5 mil. Kč|1500000",
          "2,01 mil Kč|2010000",
          "0 Kč|0",
          // R1 (FIX-B): a "mil." amount later in the text never wins over the price before it
          "3 010 000 Kč (sleva 0,5 mil.)|3010000",
          "6 010 000 Kč (za nemovitost), sleva 1 mil.|6010000",
          "Cena 4,21 mil. Kč, dříve 4 510 000 Kč|4210000",
          "12,51 mil. Kč|12510000",
        })
    void numbersAreReadAsDigits(String text, long expected) {
      assertThat(PriceParser.parse(text)).isEqualTo(Price.of(expected));
      assertThat(PriceParser.amount(text)).hasValue(expected);
    }

    @ParameterizedTest
    @ValueSource(
        strings = {"Cena na vyžádání", "Dohodou", "V textu", "Nabídněte", "Info v RK", "Zdarma"})
    void textPricesAreOnRequest(String text) {
      Price p = PriceParser.parse(text);
      assertThat(p.onRequest()).isTrue();
      assertThat(p.czk()).isNull();
      assertThat(p.note()).isEqualTo(text);
    }

    @Test
    void blankMeansNotObserved() {
      assertThat(PriceParser.parse(null)).isNull();
      assertThat(PriceParser.parse("  ")).isNull();
      assertThat(PriceParser.amount("Dohodou")).isEmpty();
    }

    @Test
    void longNotesAreCut() {
      Price p = PriceParser.parse("x".repeat(300));
      assertThat(p.note()).hasSize(PriceParser.MAX_NOTE_LENGTH);
    }
  }

  @Nested
  class AgencyRefNormalizerTest {

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = {
          "IDNES-923-NP00023|923-NP00023",
          "(ID 923-NP00023)|923-NP00023",
          " id 923-np00023 |923-NP00023",
          "ID: 007-N01234|007-N01234",
          "0042|0042",
          "idnes-AB 12|AB 12",
        })
    void normalises(String raw, String expected) {
      assertThat(AgencyRefNormalizer.normalize(raw)).isEqualTo(expected);
    }

    @Test
    void blankIsNull() {
      assertThat(AgencyRefNormalizer.normalize(null)).isNull();
      assertThat(AgencyRefNormalizer.normalize(" ( ) ")).isNull();
      assertThat(AgencyRefNormalizer.normalize("IDNES-")).isNull();
    }
  }

  @Nested
  class AgencyNamesTest {

    @ParameterizedTest
    @ValueSource(
        strings = {
          "M&M reality holding a.s.",
          "RE/MAX Alfa",
          "REMAX Pro",
          "Century 21 Optimal",
          "Bydlení Ostrava s.r.o.",
          "Real Estate Group, spol. s r.o.",
          "RK Domov",
          "Realitní kancelář Novák",
          "MORAVIA INVEST v.o.s.",
          "Finreal Holding",
          "Nemovitosti Plus",
          "Bezrealitky",
          "Stavební bytové družstvo",
        })
    void companies(String name) {
      assertThat(AgencyNames.looksLikeCompany(name)).isTrue();
      assertThat(AgencyNames.companyOrNull(" " + name + " ")).isEqualTo(name);
    }

    @ParameterizedTest
    @ValueSource(
        strings = {
          "Jan Novák",
          "Makléř Anonym",
          "Ing. Petra Svobodová",
          "Prodejce",
          "Marek Ras",
          "Anna Sróková",
          "Tomáš Kasa",
          "",
        })
    void people(String name) {
      assertThat(AgencyNames.looksLikeCompany(name)).isFalse();
      assertThat(AgencyNames.companyOrNull(name)).isNull();
    }

    @Test
    void nullIsNotACompany() {
      assertThat(AgencyNames.looksLikeCompany(null)).isFalse();
      assertThat(AgencyNames.companyOrNull(null)).isNull();
    }

    /** Label shapes seen live (idnes brand labels); every name here is invented. */
    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        nullValues = "NULL",
        value = {
          // persons, job titles and degrees are never stored
          "Jan Novák|NULL",
          "Ing. Jana Nováková|NULL",
          "JAN NOVÁK|NULL",
          "Makléř Anonym|NULL",
          "realitní makléřka|NULL",
          "Jana Nováková, realitní makléřka|NULL",
          "Lenka Vzorová, realitní specialistka|NULL",
          "Ing. Petr Vzorový, realitní poradce|NULL",
          "Ing. Jan Novák, Ph.D.|NULL",
          "Realitní makléř Jan Novák|NULL",
          "FÉROVÍ MAKLÉŘI|NULL",
          "Pokusny|NULL",
          // a broker's full name inside a brand without a legal form
          "Jana Nováková Reality|NULL",
          "Finanční a realitní služby Lenka Vzorová|NULL",
          "Novák Investice Petr Příkladný|NULL",
          "JAN NOVÁK REALITY|NULL",
          "Petr Vzorový realitní služby|NULL",
          // ... but given names in brands stay
          "Stela reality|Stela reality",
          "Adam Reality|Adam Reality",
          "Realitní kancelář TOM|Realitní kancelář TOM",
          "RK LENKA|RK LENKA",
          // a legal form always makes a company, also one named after a person
          "Jan Novák s.r.o.|Jan Novák s.r.o.",
          "Jana Nováková a.s.|Jana Nováková a.s.",
          "Petr Vzorový spol. s r.o.|Petr Vzorový spol. s r.o.",
          "Lenka Vzorová k.s.|Lenka Vzorová k.s.",
          "Jan Novák v.o.s.|Jan Novák v.o.s.",
          "Jana Nováková z.s.|Jana Nováková z.s.",
          "Jana Nováková reality s.r.o.|Jana Nováková reality s.r.o.",
          "KAREL VZOR Real Estate Group s.r.o.|KAREL VZOR Real Estate Group s.r.o.",
          "Petr Vzorový, s.r.o.|Petr Vzorový, s.r.o.",
          // mixed labels keep the company part
          "Jan Novák - RE/MAX Alfa|RE/MAX Alfa",
          "RE/MAX Alfa - Jan Novák|RE/MAX Alfa",
          "Jan Novák, Vzor reality & finance|Vzor reality & finance",
          "JAN NOVÁK - VZOR REALITY|VZOR REALITY",
          "Jana Nováková, realitní makléřka, VZOR reality s.r.o.|VZOR reality s.r.o.",
          // a legal form belongs to the name before it
          "Vzor reality & finance, a.s.|Vzor reality & finance, a.s.",
          "Reality Příklad, s.r.o.|Reality Příklad, s.r.o.",
          "Bydlíme Vzorně, s.r.o.|Bydlíme Vzorně, s.r.o.",
          "Jan Novák - Bydlíme Vzorně, s.r.o.|Bydlíme Vzorně, s.r.o.",
          "realitní makléřka, s.r.o.|NULL",
          "VZOR - REALITY, realitní a úvěrová kancelář s.r.o."
              + "|VZOR - REALITY, realitní a úvěrová kancelář s.r.o.",
          "Makléřská kancelář XY s.r.o.|Makléřská kancelář XY s.r.o.",
          "VZOR realitní kancelář|VZOR realitní kancelář",
          "Realitka Epsilon s.r.o.|Realitka Epsilon s.r.o.",
        })
    void companyOrNullFromALabel(String label, String expected) {
      assertThat(AgencyNames.companyOrNull(label)).isEqualTo(expected);
      // the whole label is a company exactly when it is kept unchanged
      assertThat(AgencyNames.looksLikeCompany(label)).isEqualTo(label.equals(expected));
    }

    @Test
    void aMixedLabelIsNotACompanyAsAWhole() {
      assertThat(AgencyNames.looksLikeCompany("Jan Novák - RE/MAX Alfa")).isFalse();
      assertThat(AgencyNames.looksLikeCompany("Jana Nováková Reality")).isFalse();
      assertThat(AgencyNames.looksLikeCompany("RE/MAX Alfa")).isTrue();
      assertThat(AgencyNames.looksLikeCompany("Jan Novák s.r.o.")).isTrue();
      assertThat(AgencyNames.companyOrNull("  Jan Novák  -  RE/MAX   Alfa "))
          .isEqualTo("RE/MAX Alfa");
    }
  }

  @Nested
  class DispositionsTest {

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = {
          "2+kk|2+kk",
          "2+KK|2+kk",
          "2 + kk|2+kk",
          "3+1|3+1",
          "10+2|10+2",
          "2kk|2+kk",
          "Byt/3+1|3+1",
          "DISP_2_KK|2+kk",
          "DISP_3_1|3+1",
          "Garsoniéra|garsoniera",
          "GARSONIERA|garsoniera",
          "atypický|atyp",
          "OSTATNI|atyp",
          "1,5+1|atyp",
        })
    void canonicalValues(String raw, String expected) {
      assertThat(Dispositions.canonical(raw)).contains(expected);
      assertThat(ListingSummary.DISPOSITION_PATTERN.matcher(expected).matches()).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "pokoj", "6 a více", "Dům/Rodinný dům", "0+kk"})
    void notADisposition(String raw) {
      assertThat(Dispositions.canonical(raw)).isEmpty();
    }

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = {
          "prodej bytu 2+1 43 m²|2+1",
          "Prodej bytu 3 + KK, 68 m², Ostrava|3+kk",
          "Pronájem? ne, prodej 2kk v Porubě|2+kk",
          "Prodám garsonku v centru|garsoniera",
          "Prodej garsoniéry 28 m2|garsoniera",
          "byt 1,5+1 po rekonstrukci|atyp",
          "prodej bytu atypického 95 m²|atyp",
          "Rodinný dům 5+1 se zahradou 1 200 m2|5+1",
        })
    void freeText(String text, String expected) {
      assertThat(Dispositions.find(text)).contains(expected);
    }

    @Test
    void freeTextWithoutDisposition() {
      assertThat(Dispositions.find("prodej domu 104 m² s pozemkem 611 m²")).isEmpty();
      assertThat(Dispositions.find(null)).isEmpty();
      assertThat(Dispositions.find("cena 12+ tisíc")).isEmpty();
    }
  }

  @Nested
  class DistrictsTest {

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = {
          "Frýdek-Místek|Frýdek-Místek",
          "Frýdek - Místek|Frýdek-Místek",
          "okres Frýdek-Místek|Frýdek-Místek",
          "Okres Ostrava - město|Ostrava-město",
          "ostrava-mesto|Ostrava-město",
          "Ostrava|Ostrava-město",
          "frydek – mistek|Frýdek-Místek",
          "Nový Jičín|Nový Jičín",
          "okr. Bruntál|Bruntál",
          "KARVINÁ|Karviná",
          "Praha 4|Hlavní město Praha",
          "Hlavní město Praha|Hlavní město Praha",
          "Brno|Brno-město",
          "Brno-venkov|Brno-venkov",
        })
    void canonicalNames(String raw, String expected) {
      assertThat(Districts.canonical(raw)).contains(expected);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "Moravskoslezský kraj", "Poruba", "Ostravice"})
    void notAnOkres(String raw) {
      assertThat(Districts.canonical(raw)).isEmpty();
    }

    @Test
    void mskMembership() {
      assertThat(Districts.isMsk("okres Opava")).isTrue();
      assertThat(Districts.isMsk("Ostrava")).isTrue();
      assertThat(Districts.isMsk("Olomouc")).isFalse();
      assertThat(Districts.isMsk(null)).isFalse();
    }
  }

  @Nested
  class OkresTableTest {

    @Test
    void loadsAllOkresyFromTheCp1250Table() {
      OkresTable table = OkresTable.get();
      assertThat(table.all()).hasSize(77);
      assertThat(table.byName("Hlavní město Praha")).isPresent();
      assertThat(table.inKraj(OkresTable.MSK_KRAJ_CODE))
          .extracting(OkresTable.Okres::name)
          .containsExactly(
              "Bruntál", "Frýdek-Místek", "Karviná", "Nový Jičín", "Opava", "Ostrava-město");
      assertThat(table.byName("Ostrava-město").orElseThrow().krajName())
          .isEqualTo("Moravskoslezský");
      assertThat(OkresTable.get()).isSameAs(table);
    }

    @Test
    void namesAreUnique() {
      List<String> names = OkresTable.get().all().stream().map(OkresTable.Okres::name).toList();
      assertThat(names).doesNotHaveDuplicates();
    }
  }

  /** Re-review (FIX-D): only a leading offer segment of a URL tells a rental. */
  @Nested
  class SaleOfferTest {

    @ParameterizedTest
    @ValueSource(
        strings = {
          "/detail/pronajem/byt/ostrava-zabreh/6a449d8faaaa000000000056/",
          "/detail/podnajem/byt/ostrava/6a449d8faaaa000000000056/",
          "/pronajmu/byt/",
          "/reality/byty/pronajem/",
          "https://www.remax-czech.cz/reality/byty/pronajem/moravskoslezky-kraj/",
          "/nemovitosti-byty-domy/9000033-nabidka-pronajem-bytu-ostrava",
          "/nemovitosti-byty-domy/9000033-nabidka-podnajem-bytu-ostrava",
          "/nemovitosti-byty-domy/9000033-NABIDKA-PRONÁJEM-bytu",
        })
    void aRentalOfferSegment(String path) {
      assertThat(SaleOffer.pathNamesRentalOffer(path)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(
        strings = {
          "/detail/prodej/byt/frydek-mistek-rent/657123456ab664d7f2088d22/",
          "/inzerat/900000025/pronajem-bytu-21-44-m-ul-habrova-trinec.php",
          "/inzerat/900000025/prodam-byt-21-vhodny-k-pronajmu.php",
          "/reality/detail/900003/prodej-bytu-2-kk-46-m2-ostrava-moznost-pronajmu",
          "/reality/detail/900003/prodej-bytu-2-kk-ostrava-rent-house",
          "/nemovitosti-byty-domy/9000033-nabidka-prodej-bytu-vhodny-k-pronajmu-ostrava",
          "/reality/byty/prodej/?q=pronajem",
          "",
        })
    void noRentalOfferSegment(String path) {
      assertThat(SaleOffer.pathNamesRentalOffer(path)).isFalse();
    }

    @Test
    void offerWordsAndSlugs() {
      assertThat(SaleOffer.isRentalOffer("Pronájem")).isTrue();
      assertThat(SaleOffer.isRentalOffer("pronajmu")).isTrue();
      assertThat(SaleOffer.isRentalOffer("prodej")).isFalse();
      assertThat(SaleOffer.isRentalOffer("pronajem-bytu")).isFalse();
      assertThat(SaleOffer.isRentalOffer(null)).isFalse();
      assertThat(SaleOffer.slugNamesRentalOffer("nabidka-pronajem-bytu-ostrava")).isTrue();
      assertThat(SaleOffer.slugNamesRentalOffer("nabidka-prodej-bytu-k-pronajmu")).isFalse();
      assertThat(SaleOffer.slugNamesRentalOffer("pronajem-bytu")).isFalse();
      assertThat(SaleOffer.slugNamesRentalOffer(null)).isFalse();
      // a title's first word still tells ("Pronájem bytu …", "Pronajmu …")
      assertThat(SaleOffer.namesRental("Pronájem")).isTrue();
      assertThat(SaleOffer.namesRental("Prodej")).isFalse();
    }
  }
}
