/*
 * Tentackle - https://tentackle.org
 *
 * This library is free software; you can redistribute it and/or
 * modify it under the terms of the GNU Lesser General Public
 * License as published by the Free Software Foundation; either
 * version 2.1 of the License, or (at your option) any later version.
 *
 * This library is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the GNU
 * Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public
 * License along with this library; if not, write to the Free Software
 * Foundation, Inc., 59 Temple Place, Suite 330, Boston, MA  02111-1307  USA
 */

/**
 * Feature toggle API.
 * <p>
 * Methods annotated with {@link org.tentackle.toggle.FeatureToggle} are redirected to the implementations
 * annotated with {@link org.tentackle.toggle.Feature}, if the feature is enabled.
 * The features are evaluated by a {@link org.tentackle.toggle.FeatureProvider}.
 * The default provider is the {@link org.tentackle.toggle.DefaultFeatureProvider}, which reads the features
 * from the system preferences node {@code /org/tentackle/toggle}.
 */
package org.tentackle.toggle;
