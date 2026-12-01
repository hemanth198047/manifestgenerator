package com.example.casc.wizard;

import com.example.casc.domain.Enums.Attestation;
import com.example.casc.wizard.WizardState.Gov;

/**
 * Optional defaults for a column or field, for users who do not want to type every decision. Only EMPTY entries are filled; anything
 * the user typed or chose is never changed. The defaults are:
 * description = the description found in the source; logical element = the element whose name equals the suggested name for the column
 * (if it exists); sensitive data = No, except when the name resembles sensitive data (see PiiHints), where it stays open for review.
 */
public final class GovDefaults {
    private GovDefaults() {}

    /** Returns true when something was filled in. */
    public static boolean fill(WizardState st, Gov g, String name, String sourceDescription) {
        boolean changed = false;
        if (g.description.isBlank() && sourceDescription != null && !sourceDescription.isBlank()) {
            g.description = sourceDescription.trim();
            changed = true;
        }
        if (g.element.isBlank()) {
            String suggested = NameSuggester.suggest(name);
            if (!suggested.isBlank()) {
                for (String e : st.elementNames()) {
                    if (e.equalsIgnoreCase(suggested)) {
                        g.element = e;
                        changed = true;
                        break;
                    }
                }
            }
        }
        if (g.attestation == null && PiiHints.hint(name) == null) {
            g.attestation = Attestation.NO;
            changed = true;
        }
        return changed;
    }
}
