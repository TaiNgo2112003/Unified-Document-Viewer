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

function renderDocuments(documents) {
    caption.textContent = documents.length + (documents.length === 1 ? " document" : " documents") + " found";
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

function renderSearch(result) {
    vinLabel.textContent = "VIN " + result.vin;
    renderSources(result.sources);
    if (result.status === "FAILED") {
        showStatus("Unavailable", "error");
        showFeedback("Neither document system could be reached. Please try searching again.", "error");
        return;
    }
    if (result.status === "PARTIAL") {
        showStatus("Partial results", "warning");
        showFeedback("Some documents may be missing because a source could not be reached. Try searching again.", "warning");
    } else {
        showStatus("Complete", "success");
    }
    if (result.documents.length > 0) {
        renderDocuments(result.documents);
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
    showFeedback("Searching Sales and Service systems…");

    try {
        const response = await fetch("/api/v1/vehicles/" + encodeURIComponent(vin) + "/documents", {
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

document.querySelector("#demo-vin").addEventListener("click", () => {
    if (!searchButton.disabled) {
        vinInput.value = "TEST1234567890123";
        vinInput.focus();
    }
});
