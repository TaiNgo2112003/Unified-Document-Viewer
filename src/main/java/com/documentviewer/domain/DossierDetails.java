package com.documentviewer.domain;

import java.util.List;
import java.util.Map;

public record DossierDetails(
        VehicleProfile vehicle,
        String integrityStatus,
        List<Issue> issues,
        List<Group> groups
) {
    public record VehicleProfile(String vin, String make, String model, int year, String bodyStyle,
                                 String color, String engine, String transmission, String drive,
                                 String manufacturedAt, String modelAsset, Map<String, String> specifications,
                                 List<VehiclePhoto> photos) {
    }

    public record VehiclePhoto(String category, String url) {
    }

    public record Issue(String code, Source source, int count) {
    }

    public record Group(String logicalKey, String status, List<Version> versions) {
    }

    public record Version(Integer revision, String contentSha256, List<String> documentIds) {
    }
}
