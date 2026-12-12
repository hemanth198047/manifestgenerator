package com.example.casc.wizard;

import com.example.casc.domain.CasCManifest;
import com.example.casc.ingest.DatasetManifestCombiner;
import com.example.casc.ingest.DatasetManifestIngestion;
import com.example.casc.ingest.ManifestTables;
import com.example.casc.ingest.SourceInput;
import com.example.casc.json.Json;
import com.example.casc.manifest.ManifestMapper;
import com.example.casc.validation.Finding;
import java.util.ArrayList;
import java.util.List;

/**
 * Builds the dataset manifests (one per table, "datasets" section) from the wizard's assembled manifest and the
 * dataset settings. It reuses the same generator as "ingest --manifest-input".
 */
public final class DatasetService {
    private DatasetService() {}

    private static final String CSV_NAME = "dataset-settings.csv";
    public static final String MANIFEST_NAME = "wizard-manifest.json";

    /** Tables found in the databases section of the assembled manifest. */
    public static List<ManifestTables.Table> tables(CasCManifest manifest) {
        return ManifestTables.read(manifestInput(manifest)).tables();
    }

    public static DatasetManifestIngestion.Result generate(WizardState st, CasCManifest manifest) {
        WizardState.Datasets d = st.datasets;
        StringBuilder csv = new StringBuilder("table name,domain,boundary,line of business,geography,process,upstream dataset,producer eonid\n");
        for (ManifestTables.Table t : tables(manifest)) {
            WizardState.Datasets.Table x = d.tables.getOrDefault(t.name(), new WizardState.Datasets.Table());
            csv.append(q(t.name())).append(',').append(q(pick(x.domain, d.domain))).append(',').append(q(pick(x.boundary, d.boundary))).append(',')
                    .append(q(pick(x.lob, d.lob))).append(',').append(q(pick(x.region, d.region))).append(',').append(q(pick(x.process, d.process))).append(',')
                    .append(q(x.upstream.trim())).append(',').append(q(x.eon.trim())).append('\n');
        }
        DatasetManifestIngestion.Result r = DatasetManifestIngestion.generate(manifestInput(manifest), SourceInput.of(CSV_NAME, csv.toString()), null,
                d.includeUpstream, blankToNull(d.database), blankToNull(d.schema), null);
        List<Finding> fs = new ArrayList<>();
        for (Finding f : r.findings()) {
            fs.add(forWizard(f));
        }
        return new DatasetManifestIngestion.Result(r.manifests(), fs);
    }

    /** The generator speaks of a metadata CSV and command-line flags; in the wizard the values come from the table on the Datasets page. */
    private static Finding forWizard(Finding f) {
        String path = f.path().startsWith(CSV_NAME) ? "Datasets page" + f.path().substring(CSV_NAME.length()).replaceFirst("^:line \\d+", "") : f.path();
        String fix = f.suggestion();
        if (fix.contains("metadata CSV") || fix.contains("--overwrite")) {
            fix = "Fill in the value in the table above (or in the defaults), then save.";
        }
        return new Finding(f.code(), f.severity(), path, f.message(), fix);
    }

    /** All generated manifests merged into one file; null when nothing was generated. */
    public static DatasetManifestCombiner.Result combine(DatasetManifestIngestion.Result r) {
        List<SourceInput> in = new ArrayList<>();
        for (DatasetManifestIngestion.Generated g : r.manifests()) {
            in.add(SourceInput.of(g.fileName(), g.content()));
        }
        return in.isEmpty() ? null : DatasetManifestCombiner.combine(in, DatasetManifestCombiner.Selection.all());
    }

    public static boolean hasErrors(List<Finding> findings) {
        return findings.stream().anyMatch(f -> f.severity() == com.example.casc.validation.Severity.ERROR);
    }

    private static SourceInput manifestInput(CasCManifest m) {
        return SourceInput.of(MANIFEST_NAME, Json.write(ManifestMapper.toTree(m)));
    }

    private static String pick(String own, String dflt) {
        return own.isBlank() ? dflt.trim() : own.trim();
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    private static String q(String s) {
        return "\"" + s.replace("\"", "\"\"") + "\"";
    }
}
