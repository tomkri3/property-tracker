package cz.propertytracker.source.common;

import static org.assertj.core.api.Assertions.assertThat;

import cz.propertytracker.privacy.PiiRedactor;
import cz.propertytracker.source.BuildingFeatures;
import cz.propertytracker.source.BuildingFeatures.Answer;
import cz.propertytracker.source.BuildingFeatures.Condition;
import cz.propertytracker.source.BuildingFeatures.Evidence;
import cz.propertytracker.source.BuildingFeatures.Heating;
import cz.propertytracker.source.common.BuildingFeatureExtractor.Fields;
import cz.propertytracker.source.common.BuildingFeatureExtractor.TextFindings;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** {@link BuildingFeatureExtractor}: the Czech vocabulary, negations, plans and field rules. */
class BuildingFeatureExtractorTest {

  static Set<Heating> heating(String names) {
    if (names == null || names.isBlank()) {
      return EnumSet.noneOf(Heating.class);
    }
    return Arrays.stream(names.split("\\s+"))
        .map(Heating::valueOf)
        .collect(Collectors.toCollection(() -> EnumSet.noneOf(Heating.class)));
  }

  // --- heating in text ------------------------------------------------------------------------

  @ParameterizedTest(name = "{0}")
  @CsvSource(
      delimiter = '|',
      nullValues = "-",
      value = {
        "Vytápění plynovým kotlem.                                | GAS",
        "Vytápění zemním plynem i kotlem na tuhá paliva.          | GAS SOLID_FUEL",
        "Topení je plynové.                                       | GAS",
        "Nový kondenzační kotel.                                  | GAS",
        "Elektrický kotel, v ložnicích přímotopy.                 | ELECTRIC",
        "V pokojích akumulační kamna.                             | ELECTRIC",
        "Vytápění tepelným čerpadlem vzduch-voda.                 | HEAT_PUMP",
        "Technické provedení: • Tepelné čerpadlo • Podlahovka     | HEAT_PUMP",
        "V obývacím pokoji krbová kamna.                          | SOLID_FUEL",
        "Kotel na pelety, zásobník.                               | SOLID_FUEL",
        "Byt je vytápěn centrálním / dálkovým topením.            | DISTRICT",
        "Teplo dodává CZT.                                        | DISTRICT",
        "Solární vytápění.                                        | SOLAR",
        "Fotovoltaika pro přitápění v zimě.                       | SOLAR",
        "Dům bez plynu, vytápění tepelným čerpadlem.              | HEAT_PUMP",
        "Dům bude vytápěn tepelným čerpadlem.                     | HEAT_PUMP",
        "Na pozemku je plyn, voda, elektřina.                     | -",
        "Elektřina a plyn se hradí samostatně.                    | -",
        "Obývací pokoj s krbem a výhledem.                        | -",
        "Krb na bioetanol, bez přikládání dřeva.                  | -",
        "Možnost instalace tepelného čerpadla.                    | -",
        "Nízké náklady na vytápění a elektřinu.                   | -",
        "Fotovoltaická elektrárna na střeše.                      | -",
        "Dům nemá plynový kotel.                                  | -",
        "Vytápění: plyn.                                          | GAS",
        "Ústřední topení, kotel na plyn.                          | GAS",
        "Výměna plynového kotle v roce 2020.                      | GAS",
        "Původně kotel na uhlí, nyní tepelné čerpadlo.            | HEAT_PUMP",
      })
  void heatingFromText(String text, String expected) {
    assertThat(BuildingFeatureExtractor.readText(text).heating()).isEqualTo(heating(expected));
  }

  @Test
  void heatingPhrasesAreTheMatchedWordsAsWrittenOverlapsMerged() {
    TextFindings t =
        BuildingFeatureExtractor.readText(
            "Byt je vytápěn centrálním / dálkovým topením. Plus krbová kamna.");
    assertThat(t.heatingPhrases())
        .containsExactly("vytápěn centrálním / dálkovým topením", "krbová kamna");
  }

  // --- insulation in text ---------------------------------------------------------------------

  @ParameterizedTest(name = "{0}")
  @CsvSource(
      delimiter = '|',
      value = {
        "Dům je zateplený.                                         | YES",
        "Bytový dům je po revitalizaci a je kompletně zateplený.   | YES",
        "Kontaktní zateplení fasády.                               | YES",
        "Zateplovací systém ETICS.                                 | YES",
        "V roce 2015 proběhlo zateplení domu.                      | YES",
        "Nová okna, fasáda, zateplení, nové vchodové dveře.        | YES",
        "Nízkoenergetický dům.                                     | YES",
        "Fasáda zateplená, garáž nezateplená.                      | YES",
        "Dům není zateplený.                                       | NO",
        "Nezateplená fasáda.                                       | NO",
        "Dům je bez zateplení.                                     | NO",
        "Chybí zateplení.                                          | NO",
        "Zateplení chybí.                                          | NO",
        "Nutné zateplení fasády.                                   | NO",
        "Dům je nutné zateplit.                                    | NO",
        "Plánované zateplení domu v roce 2027.                     | UNKNOWN",
        "Možnost zateplení s dotací.                               | UNKNOWN",
        "Dům lze zateplit.                                         | UNKNOWN",
        "Dům připravený k zateplení.                               | UNKNOWN",
        "Zateplení: ne.                                            | NO",
        "Zateplení: ano.                                           | YES",
        "Dům s krásnou zahradou.                                   | UNKNOWN",
      })
  void insulationFromText(String text, Answer expected) {
    assertThat(BuildingFeatureExtractor.readText(text).insulation()).isEqualTo(expected);
  }

  // --- reconstruction in text -----------------------------------------------------------------

  @ParameterizedTest(name = "{0}")
  @CsvSource(
      delimiter = '|',
      nullValues = "-",
      value = {
        "Byt po rekonstrukci.                                          | YES     | -",
        "Dům po kompletní rekonstrukci v roce 2019.                    | YES     | 2019",
        "Byt prošel v roce 2016 kompletní a vkusnou rekonstrukcí.      | YES     | 2016",
        "Kompletně zrekonstruovaný řadový dům.                         | YES     | -",
        "Rekonstruováno 2018.                                          | YES     | 2018",
        "Rekonstrukce proběhla v roce 2012.                            | YES     | 2012",
        "Rekonstrukce v roce 2010, nová okna.                          | YES     | 2010",
        "Částečná rekonstrukce (okna, střecha).                        | YES     | -",
        "Byt prošel částečnou rekonstrukcí.                            | YES     | -",
        "Kuchyně prošla rekonstrukcí v roce 2025.                      | YES     | 2025",
        "Dům z roku 1930 po rekonstrukci.                              | YES     | -",
        "Koupelna a wc po rekonstrukci, zbytek bytu v původním stavu.  | YES     | -",
        "Byt je před rekonstrukcí.                                     | NO      | -",
        "Dům vhodný k rekonstrukci.                                    | NO      | -",
        "Prodej domu k rekonstrukci z roku 1975.                       | NO      | -",
        "Nutná rekonstrukce.                                           | NO      | -",
        "Dům vyžaduje kompletní rekonstrukci.                          | NO      | -",
        "Byt v původním stavu.                                         | NO      | -",
        "Byt nebyl rekonstruován.                                      | NO      | -",
        "Ihned k nastěhování nebo k rekonstrukci dle Vašich představ.  | NO      | -",
        "Po rekonstrukci zde vznikne krásné bydlení.                   | UNKNOWN | -",
        "Bez nutnosti rekonstrukce, ihned k bydlení.                   | UNKNOWN | -",
        "Dům bude zrekonstruován.                                      | UNKNOWN | -",
        "Krásná zahrada.                                               | UNKNOWN | -",
        "Dům prošel v letech 2010–2015 rekonstrukcí.                   | YES     | 2015",
        "Původní stavba z roku 1930.                                   | UNKNOWN | -",
        "Byt v původním stavu, zděné jádro.                            | NO      | -",
      })
  void reconstructionFromText(String text, Answer expected, Integer year) {
    TextFindings t = BuildingFeatureExtractor.readText(text);
    assertThat(t.reconstructed()).isEqualTo(expected);
    assertThat(t.reconstructionYear()).isEqualTo(year);
  }

  // --- energy class ---------------------------------------------------------------------------

  @ParameterizedTest(name = "{0}")
  @CsvSource(
      delimiter = '|',
      nullValues = "-",
      value = {
        "Energetický štítek: G                                  | G",
        "Energetická náročnost budovy C. Přímý majitel.         | C",
        "Dle aktuálního PENB spadá do energetické třídy C.      | C",
        "PENB: G - mimořádně nehospodárná                       | G",
        "Třída energetické náročnosti budovy B.                 | B",
        "Energetický průkaz: E                                  | E",
        "Průkaz energetické náročnosti budovy: D                | D",
        "PENB a revize kotle doložíme.                          | -",
        "Byt s balkonem.                                        | -",
      })
  void energyClassFromText(String text, String expected) {
    assertThat(BuildingFeatureExtractor.readText(text).energyClass()).isEqualTo(expected);
  }

  @ParameterizedTest(name = "{0}")
  @CsvSource(
      delimiter = '|',
      nullValues = "-",
      value = {
        "G (vyhl. č. 264/2020 Sb.) | G",
        "B - Velmi úsporná         | B",
        "C                         | C",
        "c                         | C",
        "Třída G                   | G",
        "Mimořádně nehospodárná    | G",
        "neuvedeno                 | -",
        "UNDEFINED                 | -",
      })
  void energyClassFromAField(String value, String expected) {
    assertThat(BuildingFeatureExtractor.energyClass(value)).isEqualTo(expected);
  }

  // --- fields ---------------------------------------------------------------------------------

  @ParameterizedTest(name = "{0}")
  @CsvSource(
      delimiter = '|',
      nullValues = "-",
      value = {
        "ústřední - dálkové         | true  | DISTRICT",
        "ústřední - plynové         | true  | GAS",
        "lokální - tuhá paliva      | true  | SOLID_FUEL",
        "ústřední - elektrické      | true  | ELECTRIC",
        "Tepelné čerpadlo           | true  | HEAT_PUMP",
        "Plynový kotel              | true  | GAS",
        "Kotel na tuhá paliva       | true  | SOLID_FUEL",
        "Krbová kamna               | true  | SOLID_FUEL",
        "Akumulační kamna           | true  | ELECTRIC",
        "Plynová kamna              | true  | GAS",
        "Solární kolektory          | true  | SOLAR",
        "HEATING_GAS                | true  | GAS",
        "ústřední - plynové, lokální - tuhá paliva | true | GAS SOLID_FUEL",
        "jiné                       | true  | OTHER",
        "podlahové                  | true  | OTHER",
        "Podlahové vytápění         | false | -",
        "Přímotopy                  | false | ELECTRIC",
        "nezadáno                   | true  | -",
      })
  void heatingFromAField(String value, boolean otherIfUnmapped, String expected) {
    assertThat(BuildingFeatureExtractor.heatingCategories(value, otherIfUnmapped))
        .isEqualTo(heating(expected));
  }

  @ParameterizedTest(name = "{0}")
  @CsvSource(
      delimiter = '|',
      nullValues = "-",
      value = {
        "novostavba             | NEW_BUILD",
        "velmi dobrý stav       | VERY_GOOD",
        "Velmi dobrý            | VERY_GOOD",
        "dobrý stav             | GOOD",
        "udržovaný              | GOOD",
        "po rekonstrukci        | AFTER_RECONSTRUCTION",
        "Po rekonstrukci        | AFTER_RECONSTRUCTION",
        "před rekonstrukcí      | BEFORE_RECONSTRUCTION",
        "špatný stav            | NEEDS_WORK",
        "ve výstavbě            | UNDER_CONSTRUCTION",
        "v rekonstrukci         | UNDER_CONSTRUCTION",
        "projekt                | UNDER_CONSTRUCTION",
        "k demolici             | DEMOLITION",
        "VERY_GOOD              | VERY_GOOD",
        "GOOD                   | GOOD",
        "NEW_BUILDING           | NEW_BUILD",
        "AFTER_RECONSTRUCTION   | AFTER_RECONSTRUCTION",
        "BEFORE_RECONSTRUCTION  | BEFORE_RECONSTRUCTION",
        "BAD                    | NEEDS_WORK",
        "UNDER_CONSTRUCTION     | UNDER_CONSTRUCTION",
        "DEMOLITION             | DEMOLITION",
        "zvláštní               | OTHER",
        "UNDEFINED              | -",
        "-                      | -",
      })
  void conditionOfAField(String value, Condition expected) {
    assertThat(BuildingFeatureExtractor.condition(value)).isEqualTo(expected);
  }

  @Test
  void fieldsComeFirstAndTheTextFillsTheRest() {
    BuildingFeatures f =
        BuildingFeatureExtractor.extract(
            new Fields()
                .heating("ústřední - dálkové")
                .condition("po rekonstrukci")
                .reconstruction("2025")
                .energyClass("C (vyhl. č. 148/2007 Sb.)"),
            "Prodej rodinného domu",
            "Kompletně zrekonstruovaný dům, vytápění plynovým kotlem. Fasáda je zateplená.");
    assertThat(f.heating()).containsExactly(Heating.DISTRICT);
    assertThat(f.heatingRaw()).isEqualTo("ústřední - dálkové");
    assertThat(f.heatingEvidence()).isEqualTo(Evidence.FIELD);
    assertThat(f.reconstructed()).isEqualTo(Answer.YES);
    assertThat(f.reconstructionYear()).isEqualTo(2025);
    assertThat(f.reconstructionEvidence()).isEqualTo(Evidence.FIELD);
    assertThat(f.buildingCondition()).isEqualTo(Condition.AFTER_RECONSTRUCTION);
    assertThat(f.buildingConditionRaw()).isEqualTo("po rekonstrukci");
    assertThat(f.energyClass()).isEqualTo("C");
    assertThat(f.insulation()).isEqualTo(Answer.YES);
    assertThat(f.insulationEvidence()).isEqualTo(Evidence.TEXT);
  }

  @Test
  void aFieldConditionBeatsTheTextAndTheTextYearFillsAFieldYes() {
    BuildingFeatures before =
        BuildingFeatureExtractor.extract(
            new Fields().condition("před rekonstrukcí"), "Byt po rekonstrukci v roce 2010.");
    assertThat(before.reconstructed()).isEqualTo(Answer.NO);
    assertThat(before.reconstructionEvidence()).isEqualTo(Evidence.FIELD);
    assertThat(before.reconstructionYear()).isNull();

    BuildingFeatures after =
        BuildingFeatureExtractor.extract(
            new Fields().condition("Po rekonstrukci"), "Rekonstrukce proběhla v roce 2010.");
    assertThat(after.reconstructed()).isEqualTo(Answer.YES);
    assertThat(after.reconstructionYear()).isEqualTo(2010);
    assertThat(after.reconstructionEvidence()).isEqualTo(Evidence.FIELD);
  }

  @Test
  void aUnitConditionIsTheConditionOnlyWithoutABuildingOneButAlwaysCountsForReconstruction() {
    BuildingFeatures f =
        BuildingFeatureExtractor.extract(
            new Fields().condition("dobrý stav").unitCondition("před rekonstrukcí"));
    assertThat(f.buildingCondition()).isEqualTo(Condition.GOOD);
    assertThat(f.reconstructed()).isEqualTo(Answer.NO);
    assertThat(f.reconstructionEvidence()).isEqualTo(Evidence.FIELD);

    BuildingFeatures unitOnly =
        BuildingFeatureExtractor.extract(new Fields().unitCondition("novostavba"));
    assertThat(unitOnly.buildingCondition()).isEqualTo(Condition.NEW_BUILD);
    assertThat(unitOnly.buildingConditionRaw()).isEqualTo("novostavba");
  }

  @Test
  void textAloneGivesTextEvidenceAndUnknownsWhenSilent() {
    BuildingFeatures f = BuildingFeatureExtractor.fromText("Prodej bytu 2+1", null, " ");
    assertThat(f.heating()).isNull();
    assertThat(f.insulation()).isEqualTo(Answer.UNKNOWN);
    assertThat(f.insulationEvidence()).isNull();
    assertThat(f.reconstructed()).isEqualTo(Answer.UNKNOWN);
    assertThat(f.buildingCondition()).isNull();
    assertThat(f.energyClass()).isNull();

    BuildingFeatures g =
        BuildingFeatureExtractor.fromText(
            "Dům po rekonstrukci", "Vytápění tepelným čerpadlem. PENB: B");
    assertThat(g.heating()).containsExactly(Heating.HEAT_PUMP);
    assertThat(g.heatingRaw()).isEqualTo("tepelným čerpadlem");
    assertThat(g.heatingEvidence()).isEqualTo(Evidence.TEXT);
    assertThat(g.reconstructed()).isEqualTo(Answer.YES);
    assertThat(g.reconstructionEvidence()).isEqualTo(Evidence.TEXT);
    assertThat(g.energyClass()).isEqualTo("B");
  }

  @Test
  void aLowEnergyFieldIsInsulationFromAField() {
    BuildingFeatures f =
        BuildingFeatureExtractor.extract(
            new Fields().insulation(Answer.YES), "Dům není zateplený.");
    assertThat(f.insulation()).isEqualTo(Answer.YES);
    assertThat(f.insulationEvidence()).isEqualTo(Evidence.FIELD);
  }

  @Test
  void aReconstructionFieldMayBeAYearAWordOrAFlag() {
    assertThat(BuildingFeatureExtractor.extract(new Fields().reconstruction("2019")))
        .extracting(BuildingFeatures::reconstructed, BuildingFeatures::reconstructionYear)
        .containsExactly(Answer.YES, 2019);
    assertThat(
            BuildingFeatureExtractor.extract(new Fields().reconstruction("true")).reconstructed())
        .isEqualTo(Answer.YES);
    assertThat(
            BuildingFeatureExtractor.extract(new Fields().reconstruction("BEFORE_RECONSTRUCTION"))
                .reconstructed())
        .isEqualTo(Answer.NO);
    assertThat(
            BuildingFeatureExtractor.extract(new Fields().reconstruction("2999")).reconstructed())
        .isEqualTo(Answer.UNKNOWN);
  }

  // --- review R1: false positives (FIX-B) -----------------------------------------------------

  /** A negation, a need, a plan or a future inside the phrase; "bez" only right before it. */
  @ParameterizedTest(name = "{0}")
  @CsvSource(
      delimiter = '|',
      nullValues = "-",
      value = {
        "Rekonstrukce nebyla provedena.                         | NO      | -",
        "Rekonstrukce bytu nebyla dosud provedena.              | NO      | -",
        "Rekonstrukce musí být provedena kupujícím.             | NO      | -",
        "Rekonstrukce bude provedena v roce 2027.               | UNKNOWN | -",
        "Rekonstrukce bude dokončena v březnu 2027.             | UNKNOWN | -",
        "Rekonstrukce je v plánu, proběhne v roce 2027.         | UNKNOWN | -",
        "Prodám byt 3+1 bez RK po rekonstrukci.                 | YES     | -",
        "Byt bez balkonu po kompletní rekonstrukci.             | YES     | -",
        "Byt bez rekonstrukce.                                  | UNKNOWN | -",
        "Ideální byt po rekonstrukci.                           | YES     | -",
        "Byt je po rekonstrukci a můžete se ihned nastěhovat.   | YES     | -",
        "Po rekonstrukci zde vznikne krásné bydlení.            | UNKNOWN | -",
      })
  void r1ReconstructionNegationsPlansAndBez(String text, Answer expected, Integer year) {
    TextFindings t = BuildingFeatureExtractor.readText(text);
    assertThat(t.reconstructed()).isEqualTo(expected);
    assertThat(t.reconstructionYear()).isEqualTo(year);
  }

  /** Areas, prices and construction years are no reconstruction years; a range gives its last. */
  @ParameterizedTest(name = "{0}")
  @CsvSource(
      delimiter = '|',
      nullValues = "-",
      value = {
        "Dům po rekonstrukci, pozemek 2000 m2.                  | -",
        "Dům po rekonstrukci, pozemek o výměře 2000 m2.         | -",
        "Rodinný dům po rekonstrukci se zahradou 1950 m2.       | -",
        "Rodinný dům po rekonstrukci, zahrada 1950 m².          | -",
        "Byt po rekonstrukci za 1990 000 Kč.                    | -",
        "Dům (1975) po rekonstrukci.                            | -",
        "Dům z roku 1975 po rekonstrukci.                       | -",
        "Byt po rekonstrukci v letech 2015-2018.                | 2018",
        "Rekonstrukce v roce 2015–2018.                         | 2018",
        "Byt po rekonstrukci r. 2008.                           | 2008",
        "Byt po rekonstrukci v roce 2019, pozemek 2000 m2.      | 2019",
        "Rekonstruováno 2018.                                   | 2018",
        "Rekonstrukce (2019), nová okna.                        | 2019",
        "V roce 2020 proběhla rekonstrukce koupelny.            | 2020",
      })
  void r1ReconstructionYears(String text, Integer year) {
    TextFindings t = BuildingFeatureExtractor.readText(text);
    assertThat(t.reconstructed()).isEqualTo(Answer.YES);
    assertThat(t.reconstructionYear()).isEqualTo(year);
  }

  @Test
  void r1AFieldYesTakesNoYearFromALandArea() {
    BuildingFeatures f =
        BuildingFeatureExtractor.extract(
            new Fields().condition("po rekonstrukci"),
            "Dům po rekonstrukci, pozemek o výměře 2000 m2.");
    assertThat(f.reconstructed()).isEqualTo(Answer.YES);
    assertThat(f.reconstructionEvidence()).isEqualTo(Evidence.FIELD);
    assertThat(f.reconstructionYear()).isNull();
  }

  /** The rest of the clause is read, not only its first word. */
  @ParameterizedTest(name = "{0}")
  @CsvSource(
      delimiter = '|',
      value = {
        "Zateplení nebylo provedeno.                            | NO",
        "Zateplení dosud neproběhlo.                            | NO",
        "Zateplení zatím není.                                  | NO",
        "Zateplení je v plánu.                                  | UNKNOWN",
        "Zateplení domu se plánuje na příští rok.               | UNKNOWN",
        "Zateplení fasády proběhne v příštím roce.              | UNKNOWN",
        "Dům bez sklepa je zateplený.                           | YES",
        "Dům je zateplený a nemá vlhké zdi.                     | YES",
        "Zateplení domu, nová okna.                             | YES",
      })
  void r1InsulationNegationsAndPlansLaterInTheClause(String text, Answer expected) {
    assertThat(BuildingFeatureExtractor.readText(text).insulation()).isEqualTo(expected);
  }

  /** A gas cooker is no gas heating; remote control is no district heating. */
  @ParameterizedTest(name = "{0}")
  @CsvSource(
      delimiter = '|',
      nullValues = "-",
      value = {
        "V kuchyni plynový sporák a kotel na tuhá paliva.       | SOLID_FUEL",
        "Plynový sporák, ústřední topení.                       | CENTRAL",
        "Chytrá domácnost s dálkovým ovládáním topení.          | -",
        "Plynový kotel s dálkově ovládaným topením.             | GAS",
        "Topení na elektřinu.                                   | ELECTRIC",
        "Vytápění na elektřinu, ohřev vody bojlerem.            | ELECTRIC",
        "Plynový kondenzační kotel.                             | GAS",
        "Vytápění dálkovým centrálním topením.                  | DISTRICT",
        "Elektrický přímotopný kotel.                           | ELECTRIC",
      })
  void r1HeatingCookersAndRemoteControls(String text, String expected) {
    assertThat(BuildingFeatureExtractor.readText(text).heating()).isEqualTo(heating(expected));
  }

  // --- FIX-C: misfires seen in live data (paraphrased) ----------------------------------------

  /** An outbuilding, a public place, the area or a loan is not the property. */
  @ParameterizedTest(name = "{0}")
  @CsvSource(
      delimiter = '|',
      value = {
        // another object: nothing
        "U domu je studna a zateplená hospodářská budova.                | UNKNOWN",
        "Na zahradě stojí samostatná zateplená dílna.                     | UNKNOWN",
        "Zateplená garáž s novými vraty.                                  | UNKNOWN",
        "Garáž je zateplená.                                              | UNKNOWN",
        "Státní půjčka vám pokryje náklady na zateplení.                  | UNKNOWN",
        "Nabízíme výhodný úvěr na zateplení fasády.                       | UNKNOWN",
        "Možnost financování se týká například zateplení.                 | UNKNOWN",
        // the property: still YES
        "Dům i garáž jsou zateplené.                                      | YES",
        "Dům v klidné lokalitě je zateplený.                              | YES",
        "Součástí domu je garáž a je zateplený z boční strany.            | YES",
        "Zateplená fasáda.                                                | YES",
        "Nová fasáda se zateplením.                                       | YES",
        "Nízké náklady na vytápění díky zateplení.                        | YES",
      })
  void fixCInsulationOfAnotherObjectDoesNotCount(String text, Answer expected) {
    assertThat(BuildingFeatureExtractor.readText(text).insulation()).isEqualTo(expected);
  }

  @ParameterizedTest(name = "{0}")
  @CsvSource(
      delimiter = '|',
      nullValues = "-",
      value = {
        // another object, an ongoing reconstruction: nothing
        "V nedalekém parku se nachází zrekonstruovaný aquapark.            | UNKNOWN | -",
        "Kousek od domu je zrekonstruovaný aqupark.                       | UNKNOWN | -",
        "Celá lokalita prochází rozsáhlou rekonstrukcí.                   | UNKNOWN | -",
        "Lokalita po rekonstrukci nabízí nové chodníky.                   | UNKNOWN | -",
        "V roce 2019 proběhla rekonstrukce náměstí.                       | UNKNOWN | -",
        "Škola po rekonstrukci je pět minut pěšky.                        | UNKNOWN | -",
        "V blízkosti najdete zrekonstruovaný park.                        | UNKNOWN | -",
        "Obě vedlejší budovy byly rekonstruovány v roce 2010.             | UNKNOWN | -",
        "Garáž k rekonstrukci.                                            | UNKNOWN | -",
        "Celý bytový dům aktuálně prochází kompletní rekonstrukcí.        | UNKNOWN | -",
        "Sousední hotel právě prochází kompletní rekonstrukcí.            | UNKNOWN | -",
        // the property: still YES
        "Dům v klidné lokalitě po rekonstrukci.                           | YES     | -",
        "Byt po rekonstrukci nedaleko parku.                              | YES     | -",
        "Byt po rekonstrukci naproti škole.                               | YES     | -",
        "Dům i garáž po rekonstrukci.                                     | YES     | -",
        "Dům se zahradou a garáží po rekonstrukci.                        | YES     | -",
        "Dům po celkové rekonstrukci.                                     | YES     | -",
        "Kompletně zrekonstruovaný dům.                                   | YES     | -",
        "Rekonstrukce v roce 2018.                                        | YES     | 2018",
        "Na vás čeká krásně zrekonstruovaný byt.                          | YES     | -",
      })
  void fixCReconstructionOfAnotherObjectDoesNotCount(String text, Answer expected, Integer year) {
    TextFindings t = BuildingFeatureExtractor.readText(text);
    assertThat(t.reconstructed()).isEqualTo(expected);
    assertThat(t.reconstructionYear()).isEqualTo(year);
  }

  /** A construction year is never the reconstruction year; "několika rekonstrukcemi" is YES. */
  @ParameterizedTest(name = "{0}")
  @CsvSource(
      delimiter = '|',
      nullValues = "-",
      value = {
        "Dům byl postaven v roce 1919 a v průběhu let prošel několika rekonstrukcemi. | -",
        "Dům postavený v roce 1975 prošel rekonstrukcí.                              | -",
        "V roce 1930 postavený dům prošel rekonstrukcí.                              | -",
        "Dům byl zkolaudován v roce 1980 a od té doby prošel částečnou rekonstrukcí. | -",
        "Dům byl kolaudován v roce 2014, letos proběhla jeho kompletní rekonstrukce. | -",
        "Rok výstavby 1975, rekonstrukce 2019.                                       | 2019",
        "Dům byl postaven v roce 1970 a v roce 2015 prošel rekonstrukcí.             | 2015",
        "Kolaudace 2008, po rekonstrukci v roce 2020.                                | 2020",
        "Dům byl zkolaudován v roce 2015, kdy prošel rozsáhlou rekonstrukcí.         | 2015",
      })
  void fixCAConstructionYearIsNoReconstructionYear(String text, Integer year) {
    TextFindings t = BuildingFeatureExtractor.readText(text);
    assertThat(t.reconstructed()).isEqualTo(Answer.YES);
    assertThat(t.reconstructionYear()).isEqualTo(year);
  }

  /**
   * A "no" about the whole property beats a limited "yes" (NO); with an unlimited "yes" as well the
   * text contradicts itself (UNKNOWN). A "no" about a part or the rest does not.
   */
  @ParameterizedTest(name = "{0}")
  @CsvSource(
      delimiter = '|',
      value = {
        "Dům není zateplený, pouze jedna místnost v podkroví má zateplení.   | NO",
        "Dům není zateplený, zateplený je jen strop.                        | NO",
        "Objekt není zateplen, zateplený je pouze strop garáže.             | NO",
        "Dům není zateplený a spadá do třídy E. Zatepleny jsou pouze půdní prostory. | NO",
        "Fasáda zateplená není, strop je zateplený.                         | NO",
        "Dům není zateplený. Byt je zateplený.                              | UNKNOWN",
        "Střecha domu není zateplená, fasáda je zateplená.                  | YES",
        "Fasáda zateplená, garáž nezateplená.                               | YES",
        "Zateplená střecha.                                                 | YES",
        "Dům je zateplený.                                                  | YES",
        "Dům není zateplený.                                                | NO",
      })
  void fixCAWholeNoBeatsALimitedYesForInsulation(String text, Answer expected) {
    assertThat(BuildingFeatureExtractor.readText(text).insulation()).isEqualTo(expected);
  }

  @ParameterizedTest(name = "{0}")
  @CsvSource(
      delimiter = '|',
      value = {
        "Byt nebyl rekonstruován, pouze koupelna prošla rekonstrukcí.         | NO",
        "Byt je v původním stavu, koupelna prošla rekonstrukcí.              | NO",
        "Byt v původním stavu, prošel částečnou rekonstrukcí.                | NO",
        "Dům je určen k rekonstrukci, střecha byla rekonstruována v roce 2021. | NO",
        "Nemovitost doporučujeme k rekonstrukci, před lety proběhla drobná rekonstrukce. | NO",
        "Stav objektu: před rekonstrukcí. Koupelna po rekonstrukci.         | NO",
        "Byt je v původním stavu. Vizualizace ukazuje, jak by mohl vypadat po rekonstrukci. | NO",
        "Byt je v původním stavu. Dům prošel kompletní rekonstrukcí.         | UNKNOWN",
        "Koupelna a wc po rekonstrukci, zbytek bytu v původním stavu.        | YES",
        "Byt je po rekonstrukci, chodby domu jsou v původním stavu.          | YES",
        "Koupelna po rekonstrukci.                                           | YES",
      })
  void fixCAWholeNoBeatsALimitedYesForReconstruction(String text, Answer expected) {
    assertThat(BuildingFeatureExtractor.readText(text).reconstructed()).isEqualTo(expected);
  }

  /** Reconstruction years named by a month, a season, "mezi lety", "na přelomu let", "až". */
  @ParameterizedTest(name = "{0}")
  @CsvSource(
      delimiter = '|',
      nullValues = "-",
      value = {
        "Od kompletní rekonstrukce dokončené v říjnu 2025 tu nikdo nebydlel.          | 2025",
        "V březnu 2024 prošel byt zdařilou rekonstrukcí.                              | 2024",
        "Byt prošel kompletní rekonstrukcí interiéru dokončenou v listopadu 2025.     | 2025",
        "Rekonstrukce byla dokončena v září 2025 a zahrnovala i rozvody.              | 2025",
        "Rekonstrukce proběhla v březnu 2024.                                         | 2024",
        "Byt prošel kompletní rekonstrukcí v únoru 2024.                              | 2024",
        "V letech 2 000 - 2004 byla v bytě realizována většinová rekonstrukce.        | 2004",
        "Mezi lety 2022 a 2025 proběhla rozsáhlá rekonstrukce budovy.                 | 2025",
        "V letech 2012 až 2015 prošel interiér rozsáhlou rekonstrukcí.                | 2015",
        "Na přelomu let 2003–2004 proběhla částečná rekonstrukce.                     | 2004",
        "V létě 2023 proběhla kompletní rekonstrukce.                                 | 2023",
        "Rekonstrukce 10/2025, nová kuchyň.                                           | 2025",
        "Rekonstrukce: rok 2019.                                                      | 2019",
        "Rekonstrukce dokončená 2024.                                                 | 2024",
        "Interiér je po kompletní rekonstrukci, která proběhla v roce 2020.           | 2020",
        "Spodní patro prošlo rekonstrukcí, horní patro bylo upraveno v roce 2016.     | -",
        "Byt po rekonstrukci, pozemek 2000 m2.                                        | -",
      })
  void fixCReconstructionYearsInMoreForms(String text, Integer year) {
    TextFindings t = BuildingFeatureExtractor.readText(text);
    assertThat(t.reconstructed()).isEqualTo(Answer.YES);
    assertThat(t.reconstructionYear()).isEqualTo(year);
  }

  /** Central heating without a fuel is CENTRAL; a named fuel or source replaces it. */
  @ParameterizedTest(name = "{0}")
  @CsvSource(
      delimiter = '|',
      nullValues = "-",
      value = {
        "Ústřední topení.                                       | CENTRAL",
        "Vytápění je ústřední.                                  | CENTRAL",
        "Byt má centrální vytápění.                             | CENTRAL",
        "Ústřední topení, kotel na plyn.                        | GAS",
        "Ústřední topení plynovým kotlem.                       | GAS",
        "Topení: Ústřední plynové                               | GAS",
        "Topení: ústřední - elektrické                          | ELECTRIC",
        "Ústřední dálkové topení.                               | DISTRICT",
        "Ústřední topení, v obývacím pokoji krbová kamna.       | SOLID_FUEL",
        "Bez ústředního topení.                                 | -",
        "Tepelné čerpadlo.                                      | HEAT_PUMP",
        "Dálkový rozvod tepla, plastová okna.                   | DISTRICT",
      })
  void fixCCentralHeatingInText(String text, String expected) {
    assertThat(BuildingFeatureExtractor.readText(text).heating()).isEqualTo(heating(expected));
  }

  @ParameterizedTest(name = "{0}")
  @CsvSource(
      delimiter = '|',
      nullValues = "-",
      value = {
        "CENTRAL                     | true | CENTRAL",
        "HEATING_CENTRAL             | true | CENTRAL",
        "ústřední                    | true | CENTRAL",
        "Ústřední topení             | true | CENTRAL",
        "ústřední - jiné             | true | OTHER",
        "ústřední - plynové          | true | GAS",
        "centrální zásobování teplem | true | DISTRICT",
        "OTHER                       | true | OTHER",
      })
  void fixCCentralHeatingInAField(String value, boolean otherIfUnmapped, String expected) {
    assertThat(BuildingFeatureExtractor.heatingCategories(value, otherIfUnmapped))
        .isEqualTo(heating(expected));
  }

  @Test
  void fixCAFieldThatSaysOnlyCentralTakesTheSourceTheTextNames() {
    BuildingFeatures district =
        BuildingFeatureExtractor.extract(new Fields().heating("CENTRAL"), "Dálkové vytápění.");
    assertThat(district.heating()).containsExactly(Heating.DISTRICT);
    assertThat(district.heatingEvidence()).isEqualTo(Evidence.FIELD);
    assertThat(district.heatingRaw()).isEqualTo("CENTRAL, Dálkové vytápění");

    BuildingFeatures central =
        BuildingFeatureExtractor.extract(
            new Fields().heating("CENTRAL"), "Kuchyň s plynovým sporákem.");
    assertThat(central.heating()).containsExactly(Heating.CENTRAL);
    assertThat(central.heatingRaw()).isEqualTo("CENTRAL");

    BuildingFeatures solid =
        BuildingFeatureExtractor.extract(
            new Fields().heating("CENTRAL"), "Topí se automatickým kotlem na tuhá paliva.");
    assertThat(solid.heating()).containsExactly(Heating.SOLID_FUEL);

    // a field fuel stays; CENTRAL never stands next to it
    BuildingFeatures gas =
        BuildingFeatureExtractor.extract(
            new Fields().heating("CENTRAL").heating("Plynový kotel"), "Dálkové vytápění.");
    assertThat(gas.heating()).containsExactly(Heating.GAS);
  }

  /**
   * Contact cues before ordinary words (re-review MAJOR 3): the redactor keeps them, so the text
   * stored redacted reads like the text fetched.
   */
  @ParameterizedTest(name = "{0}")
  @CsvSource(
      delimiter = '|',
      nullValues = "-",
      value = {
        "Dům čeká na svého nového majitele\\nZateplená fasáda, nová okna. | -        | YES     | UNKNOWN | -",
        "Prodej přímo od majitele\\nRekonstrukce proběhla v roce 2019.     | -        | UNKNOWN | YES     | 2019",
        "Byt hledá nové majitele\\nVytápění plynovým kotlem.               | GAS      | UNKNOWN | UNKNOWN | -",
        "Kontakt\\nPlynové topení, zateplení fasády.                       | GAS      | YES     | UNKNOWN | -",
        "Prodávající: Zateplený dům po rekonstrukci.                        | -        | YES     | YES     | -",
        "Prodej od majitele: Elektrické vytápění, dům je zateplen.         | ELECTRIC | YES     | UNKNOWN | -",
        "Informace podá makléř\\nPo rekonstrukci v roce 2018.              | -        | UNKNOWN | YES     | 2018",
      })
  void fixCRedactionLeavesFeatureWords(
      String text, String heating, Answer insulation, Answer reconstructed, Integer year) {
    String t = text.replace("\\n", "\n");
    assertThat(PiiRedactor.redact(t)).isEqualTo(t);
    TextFindings f = BuildingFeatureExtractor.readText(t);
    assertThat(f.heating()).isEqualTo(heating(heating));
    assertThat(f.insulation()).isEqualTo(insulation);
    assertThat(f.reconstructed()).isEqualTo(reconstructed);
    assertThat(f.reconstructionYear()).isEqualTo(year);
  }

  /** The text is read redacted, so the fetched and the stored (redacted) text read the same. */
  @Test
  void fixCTheFetchedAndTheStoredTextReadTheSame() {
    String raw =
        "Byt po rekonstrukci v roce 2019, dům je zateplený, vytápění plynovým kotlem.\n"
            + "Volejte makléři Ing. Radoslavu Vzorkovi, tel. 603 123 456.";
    String stored = PiiRedactor.redact(raw);
    assertThat(stored).doesNotContain("603").doesNotContain("Vzork");
    assertThat(BuildingFeatureExtractor.readText("Prodej bytu", stored))
        .isEqualTo(BuildingFeatureExtractor.readText("Prodej bytu", raw));
    assertThat(BuildingFeatureExtractor.fromText("Prodej bytu", raw).reconstructionYear())
        .isEqualTo(2019);
  }
}
