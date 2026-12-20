package com.documentviewer.application;

import com.documentviewer.domain.DocumentMetadata;
import com.documentviewer.domain.DossierDetails;
import com.documentviewer.domain.Source;
import com.documentviewer.domain.SourceResult;
import com.documentviewer.domain.SourceStatus;
import com.documentviewer.domain.Vin;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.regex.Pattern;

@Component
public class DossierReconciler {
    private static final Pattern SHA256 = Pattern.compile("[0-9a-fA-F]{64}");

    public Reconciled reconcile(String vin, List<SourceResult> sources, DossierDetails.VehicleProfile profile) {
        List<DossierDetails.Issue> issues = new ArrayList<>();
        List<SourceResult> accepted = new ArrayList<>();
        for (SourceResult source : sources) {
            if ("UPSTREAM_VIN_MISMATCH".equals(source.errorCode())) {
                issues.add(new DossierDetails.Issue("VIN_MISMATCH", source.source(), 1));
            }
            Map<String, List<DocumentMetadata>> candidates = new LinkedHashMap<>();
            for (DocumentMetadata document : source.documents()) {
                if (document.reportedVin() == null) {
                    addIssue(issues, "VIN_MISSING", source.source());
                } else if (!matchesVin(vin, document.reportedVin())) {
                    addIssue(issues, "VIN_MISMATCH", source.source());
                } else {
                    candidates.computeIfAbsent(document.sourceDocumentId(), ignored -> new ArrayList<>()).add(document);
                }
            }

            List<DocumentMetadata> safe = new ArrayList<>();
            for (List<DocumentMetadata> copies : candidates.values()) {
                DocumentMetadata first = copies.getFirst();
                boolean collision = copies.stream().anyMatch(copy ->
                        !Objects.equals(first.logicalKey(), copy.logicalKey())
                                || !Objects.equals(first.revision(), copy.revision())
                                || !Objects.equals(normalizedDigest(first.contentSha256()), normalizedDigest(copy.contentSha256())));
                if (collision) {
                    addIssue(issues, "SOURCE_ID_COLLISION", source.source());
                } else {
                    safe.add(copies.stream().max(Comparator.comparing(DocumentMetadata::createdAt)).orElseThrow());
                }
            }
            accepted.add(source.withDocuments(safe));
        }

        Map<String, List<DocumentMetadata>> byKey = new TreeMap<>();
        List<DossierDetails.Group> groups = new ArrayList<>();
        for (SourceResult source : accepted) {
            for (DocumentMetadata document : source.documents()) {
                if (!linked(document)) {
                    addIssue(issues, "UNLINKED_DOCUMENT", source.source());
                    groups.add(new DossierDetails.Group(document.id(), "UNLINKED",
                            List.of(new DossierDetails.Version(document.revision(), null, List.of(document.id())))));
                } else {
                    byKey.computeIfAbsent(document.logicalKey(), ignored -> new ArrayList<>()).add(document);
                }
            }
        }

        for (var entry : byKey.entrySet()) {
            Map<Integer, Map<String, List<String>>> revisions = new TreeMap<>(Comparator.reverseOrder());
            for (DocumentMetadata document : entry.getValue()) {
                revisions.computeIfAbsent(document.revision(), ignored -> new TreeMap<>())
                        .computeIfAbsent(document.contentSha256().toLowerCase(Locale.ROOT), ignored -> new ArrayList<>())
                        .add(document.id());
            }
            boolean conflict = revisions.values().stream().anyMatch(variants -> variants.size() > 1);
            List<DossierDetails.Version> versions = new ArrayList<>();
            for (var revision : revisions.entrySet()) {
                for (var variant : revision.getValue().entrySet()) {
                    versions.add(new DossierDetails.Version(revision.getKey(), variant.getKey(),
                            variant.getValue().stream().sorted().toList()));
                }
            }
            boolean matched = versions.stream().anyMatch(version -> version.documentIds().size() > 1);
            groups.add(new DossierDetails.Group(entry.getKey(), conflict ? "CONFLICT" : matched ? "MATCHED" : "SINGLE",
                    versions));
            if (conflict) {
                addIssue(issues, "REVISION_CONFLICT", null);
            }
        }
        groups.sort(Comparator.comparing(DossierDetails.Group::logicalKey));
        boolean review = issues.stream().anyMatch(issue -> !issue.code().equals("UNLINKED_DOCUMENT"));
        boolean incomplete = profile == null || !issues.isEmpty()
                || accepted.stream().anyMatch(source -> source.status() != SourceStatus.SUCCESS);
        String integrity = review ? "REVIEW_REQUIRED" : incomplete ? "UNVERIFIED" : "VERIFIED";
        return new Reconciled(accepted, new DossierDetails(profile, integrity, issues, groups));
    }

    static boolean matchesVin(String requested, String reported) {
        try {
            return requested.equals(Vin.normalize(reported));
        } catch (Vin.InvalidVinException exception) {
            return false;
        }
    }

    private static boolean linked(DocumentMetadata document) {
        return document.logicalKey() != null && document.revision() != null
                && document.contentSha256() != null && SHA256.matcher(document.contentSha256()).matches();
    }

    private static String normalizedDigest(String digest) {
        return digest == null ? null : digest.toLowerCase(Locale.ROOT);
    }

    private static void addIssue(List<DossierDetails.Issue> issues, String code, Source source) {
        for (int index = 0; index < issues.size(); index++) {
            DossierDetails.Issue issue = issues.get(index);
            if (issue.source() == source && issue.code().equals(code)) {
                issues.set(index, new DossierDetails.Issue(code, source, issue.count() + 1));
                return;
            }
        }
        issues.add(new DossierDetails.Issue(code, source, 1));
    }

    public record Reconciled(List<SourceResult> sources, DossierDetails dossier) {
    }
}
