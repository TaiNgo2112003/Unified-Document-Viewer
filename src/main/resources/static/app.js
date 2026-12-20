"use strict";

const form = document.querySelector("#search-form");
const vinInput = document.querySelector("#vin");
const searchButton = document.querySelector("#search-button");
const panel = document.querySelector("#result-panel");
const vinLabel = document.querySelector("#result-vin");
const overallStatus = document.querySelector("#overall-status");
const sourceStatuses = document.querySelector("#source-statuses");
const feedback = document.querySelector("#feedback");
const tableContainer = document.querySelector("#table-container");
const caption = document.querySelector("#table-caption");
const rows = document.querySelector("#document-rows");
const profilePanel = document.querySelector("#vehicle-profile");
const vehicleModel = document.querySelector("#vehicle-model");
const vehiclePhoto = document.querySelector("#vehicle-photo");
const mediaOptions = document.querySelector("#vehicle-media-options");
const mediaCaption = document.querySelector("#vehicle-media-caption");
const integrityPanel = document.querySelector("#integrity-panel");

function displayLabel(value) {
    return value.toLowerCase().replaceAll("_", " ").replace(/^./, character => character.toUpperCase());
}

function showFeedback(message, level = "") {
    feedback.className = "feedback " + level;
    feedback.textContent = message;
    feedback.hidden = false;
}

function showStatus(label, level = "") {
    overallStatus.textContent = label;
    overallStatus.className = "badge " + level;
}

function resetResult(vin) {
    panel.hidden = false;
    vinLabel.textContent = vin ? "VIN " + vin : "";
    sourceStatuses.replaceChildren();
    sourceStatuses.hidden = true;
    rows.replaceChildren();
    profilePanel.hidden = true;
    vehicleModel.removeAttribute("src");
    vehicleModel.hidden = true;
    vehiclePhoto.removeAttribute("src");
    vehiclePhoto.hidden = true;
    mediaOptions.replaceChildren();
    integrityPanel.hidden = true;
    tableContainer.hidden = true;
    feedback.hidden = true;
}

function renderSources(sources) {
    for (const source of sources) {
        const card = document.createElement("div");
        card.className = "source-card";
        const detail = document.createElement("div");
        const name = document.createElement("div");
        name.className = "source-name";
        name.textContent = displayLabel(source.source) + " system";
        const description = document.createElement("p");
        description.className = "source-detail";
        description.textContent = source.status === "SUCCESS"
            ? source.documentCount + (source.documentCount === 1 ? " document" : " documents")
            : source.status === "TIMEOUT" ? "Request timed out" : "Source unavailable";
        detail.append(name, description);
        const badge = document.createElement("span");
        badge.className = "badge " + (source.status === "SUCCESS" ? "success" : "warning");
        badge.textContent = displayLabel(source.status);
        card.append(detail, badge);
        sourceStatuses.append(card);
    }
    sourceStatuses.hidden = false;
}

function renderDocuments(documents, groups = []) {
    caption.textContent = documents.length + (documents.length === 1 ? " source record" : " source records")
        + (groups.length ? " · " + groups.length + " document groups" : "");
    for (const metadata of documents) {
        const row = rows.insertRow();
        const title = row.insertCell();
        title.textContent = metadata.title;
        const id = document.createElement("span");
        id.className = "document-id";
        id.textContent = metadata.sourceDocumentId;
        title.append(id);
        row.insertCell().textContent = displayLabel(metadata.type);
        row.insertCell().textContent = displayLabel(metadata.source);
        row.insertCell().textContent = new Intl.DateTimeFormat("en-GB", {
            dateStyle: "medium", timeStyle: "short", timeZone: "UTC"
        }).format(new Date(metadata.createdAt));
    }
    tableContainer.hidden = false;
}

function renderVehicle(vehicle) {
    if (!vehicle) return;
    document.querySelector("#vehicle-name").textContent = vehicle.year + " " + vehicle.make + " " + vehicle.model;
    const specs = document.querySelector("#vehicle-specs");
    specs.replaceChildren();
    const fields = { "Body style": vehicle.bodyStyle, "Paint": vehicle.color, "Powertrain": vehicle.engine,
        "Transmission": vehicle.transmission, "Drive": vehicle.drive, "Manufactured": vehicle.manufacturedAt,
        ...vehicle.specifications };
    for (const [label, value] of Object.entries(fields)) {
        const item = document.createElement("div");
        const term = document.createElement("dt");
        const detail = document.createElement("dd");
        term.textContent = label;
        detail.textContent = value;
        item.append(term, detail);
        specs.append(item);
    }
    renderVehicleMedia(vehicle);
    profilePanel.hidden = false;
}

function renderVehicleMedia(vehicle) {
    const labels = { EXTERIOR: "Exterior", INTERIOR: "Interior", POWERTRAIN: "Powertrain" };
    const photos = vehicle.photos ?? [];
    const tabs = [];
    mediaOptions.replaceChildren();

    function selectMedia(button, photo) {
        for (const tab of tabs) tab.setAttribute("aria-pressed", String(tab === button));
        if (photo) {
            vehicleModel.hidden = true;
            vehiclePhoto.hidden = false;
            vehiclePhoto.src = photo.url;
            vehiclePhoto.alt = "Illustrative vehicle " + labels[photo.category].toLowerCase();
            mediaCaption.textContent = labels[photo.category] + " · AI-generated illustration";
        } else {
            vehiclePhoto.hidden = true;
            vehicleModel.hidden = false;
            if (!vehicleModel.hasAttribute("src")) vehicleModel.setAttribute("src", vehicle.modelAsset);
            mediaCaption.textContent = "Interactive 3D model · drag to rotate, scroll to zoom";
        }
    }

    for (const photo of photos) {
        const button = document.createElement("button");
        button.type = "button";
        button.className = "media-option";
        const thumb = document.createElement("img");
        thumb.src = photo.url;
        thumb.alt = "";
        thumb.width = 140;
        thumb.height = 90;
        const label = document.createElement("span");
        label.textContent = labels[photo.category];
        button.append(thumb, label);
        button.addEventListener("click", () => selectMedia(button, photo));
        tabs.push(button);
        mediaOptions.append(button);
    }
    const modelButton = document.createElement("button");
    modelButton.type = "button";
    modelButton.className = "media-option model-option";
    const icon = document.createElement("span");
    icon.className = "model-icon";
    icon.textContent = "360°";
    const label = document.createElement("span");
    label.textContent = "3D model";
    modelButton.append(icon, label);
    modelButton.addEventListener("click", () => selectMedia(modelButton, null));
    tabs.push(modelButton);
    mediaOptions.append(modelButton);
    selectMedia(tabs[0], photos[0] ?? null);
}

function renderIntegrity(result) {
    const status = document.querySelector("#integrity-status");
    status.textContent = displayLabel(result.integrityStatus);
    status.className = "badge " + (result.integrityStatus === "VERIFIED" ? "success" : "warning");
    document.querySelector("#integrity-explanation").textContent = {
        VERIFIED: "All sources responded and document VIN bindings and reported revision metadata agree.",
        REVIEW_REQUIRED: "Some records require review. Documents with missing or mismatched VINs are excluded.",
        UNVERIFIED: "Some evidence is missing. Review source availability and unmatched documents."
    }[result.integrityStatus];
    const issues = document.querySelector("#integrity-issues");
    issues.replaceChildren();
    for (const issue of result.issues) {
        const li = document.createElement("li");
        li.textContent = displayLabel(issue.code) + (issue.source ? " · " + displayLabel(issue.source) : "") + " · " + issue.count;
        issues.append(li);
    }
    const groups = document.querySelector("#reconciliation-groups");
    groups.replaceChildren();
    const byId = new Map(result.documents.map(item => [item.id, item]));
    for (const group of result.groups) {
        if (!["MATCHED", "CONFLICT", "UNLINKED"].includes(group.status) && group.versions.length < 2) continue;
        const item = document.createElement("details");
        if (group.status === "CONFLICT") item.open = true;
        const summary = document.createElement("summary");
        summary.textContent = group.logicalKey + " · " + displayLabel(group.status);
        item.append(summary);
        for (const version of group.versions) {
            const line = document.createElement("p");
            const copies = version.documentIds.map(id => {
                const doc = byId.get(id);
                return doc ? displayLabel(doc.source) + " / " + doc.title : id;
            });
            line.textContent = "Revision " + (version.revision ?? "unknown") + " · " + copies.join(" + ")
                + (version.contentSha256 ? " · SHA-256 " + version.contentSha256.slice(0, 12) + "…" : "");
            item.append(line);
        }
        groups.append(item);
    }
    integrityPanel.hidden = false;
}

function renderSearch(result) {
    vinLabel.textContent = "VIN " + result.vin;
    renderSources(result.sources);
    renderVehicle(result.vehicle);
    if (result.integrityStatus) renderIntegrity(result);
    if (result.status === "FAILED") {
        showStatus("Unavailable", "error");
        showFeedback("No document system could be reached. Please try searching again.", "error");
        return;
    }
    if (result.status === "PARTIAL") {
        showStatus("Partial results", "warning");
        showFeedback("Some documents may be missing because a source could not be reached. Try searching again.", "warning");
    } else {
        showStatus("Complete", "success");
    }
    if (result.documents.length > 0) {
        renderDocuments(result.documents, result.groups);
    } else if (result.status === "COMPLETE") {
        showFeedback("No documents were found for this VIN.");
    }
}

form.addEventListener("submit", async event => {
    event.preventDefault();
    const trimmedVin = vinInput.value.trim();
    const vin = trimmedVin.toUpperCase();
    vinInput.removeAttribute("aria-invalid");
    resetResult(vin);

    if (!/^[A-HJ-NPR-Za-hj-npr-z0-9]{17}$/.test(trimmedVin)) {
        vinInput.setAttribute("aria-invalid", "true");
        vinInput.focus();
        showStatus("Invalid VIN", "error");
        showFeedback("Enter a 17-character VIN using letters and numbers, excluding I, O and Q.", "error");
        return;
    }

    vinInput.value = vin;
    searchButton.disabled = true;
    vinInput.readOnly = true;
    showStatus("Searching");
    showFeedback("Searching Sales, Service and Vehicle Registry…");

    try {
        const response = await fetch("/api/v1/vehicles/" + encodeURIComponent(vin) + "/dossier", {
            headers: { "Accept": "application/json" },
            cache: "no-store"
        });
        const result = await response.json();
        feedback.hidden = true;
        if (Array.isArray(result.sources) && Array.isArray(result.documents)) {
            renderSearch(result);
        } else {
            showStatus("Search failed", "error");
            showFeedback(result.message || "The search could not be completed. Please try again.", "error");
        }
    } catch (error) {
        showStatus("Search failed", "error");
        showFeedback("The application could not reach the server. Please try again.", "error");
    } finally {
        searchButton.disabled = false;
        vinInput.readOnly = false;
    }
});

function applyDemoVin(vin) {
    if (!searchButton.disabled) {
        vinInput.value = vin;
        form.requestSubmit();
    }
}
document.querySelector("#demo-vin").addEventListener("click", () => applyDemoVin("TEST1234567890123"));
document.querySelector("#conflict-vin").addEventListener("click", () => applyDemoVin("TEST1234567890129"));
