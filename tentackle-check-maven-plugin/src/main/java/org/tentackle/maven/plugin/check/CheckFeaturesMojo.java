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

package org.tentackle.maven.plugin.check;

import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugins.annotations.LifecyclePhase;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.Parameter;
import org.apache.maven.plugins.annotations.ResolutionScope;

import org.tentackle.buildsupport.AbstractTentackleProcessor;
import org.tentackle.common.Constants;
import org.tentackle.common.ServiceFactory;
import org.tentackle.common.StringHelper;
import org.tentackle.common.TentackleRuntimeException;
import org.tentackle.toggle.FeatureProvider;

import java.io.File;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Verifies the feature toggles.<br>
 * Checks that each {@code @FeatureToggle} finds the {@code @Feature} implementations it refers to,
 * in the same way as the {@code FeatureToggleInterceptor} does at runtime, and that the implementations
 * can be invoked instead of the toggled method. Since the {@code FeatureToggleInterceptor} replaces the method
 * invoked at the end of the interceptor chain, it also checks that the toggle is the last interceptor.
 * Furthermore, {@code @Feature}s not referred to by any toggle are reported as orphans.
 * <p>
 * The following findings are errors:
 * <ul>
 *   <li>no {@code @Feature} found for a toggle in the toggle's class or its superclasses. If the class is
 *   abstract, each concrete subclass among the checked sources must provide the feature instead</li>
 *   <li>the parameter types of the {@code @Feature} method don't match those of the toggled method</li>
 *   <li>the return type of the {@code @Feature} method is not compatible with that of the toggled method</li>
 *   <li>the same {@code @Feature} name is declared more than once in a class hierarchy</li>
 *   <li>an interceptor annotation following {@code @FeatureToggle} on the same method. Since the toggle is a
 *   hidden interceptor, the interceptors of the interface method always run before it, so only the annotations
 *   of the implementing method matter</li>
 *   <li>{@code @FeatureToggle} applied to an interface method</li>
 *   <li>malformed feature names</li>
 *   <li>orphaned {@code @Feature}s, unless {@link #failOnOrphans} is false</li>
 * </ul>
 * The following findings are warnings:
 * <ul>
 *   <li>the {@code @Feature} method throws a checked exception not declared by the toggled method</li>
 *   <li>no feature provider registered on the compile-classpath for the provider name of a toggle</li>
 * </ul>
 * The {@code locales} and {@code scriptingLanguage} parameters are not used by this goal.
 *
 * @author harald
 */
@Mojo(name = "features",
      defaultPhase = LifecyclePhase.PROCESS_CLASSES,
      requiresDependencyResolution = ResolutionScope.COMPILE,
      threadSafe = true)
public class CheckFeaturesMojo extends AbstractCheckMojo {

  /**
   * Whether orphaned features fail the build.<br>
   * A {@code @Feature} is an orphan if no {@code @FeatureToggle} in its class, a superclass or a subclass
   * among the checked sources refers to it. Set to {@code false} if a base class provides features for
   * toggles in subclasses of other modules: orphans are then reported as warnings.
   */
  @Parameter(defaultValue = "true")
  protected boolean failOnOrphans;

  private final CheckFeaturesProcessor processor;


  /**
   * Creates a mojo.
   */
  public CheckFeaturesMojo() {
    processor = new CheckFeaturesProcessor();
    addProcessor(processor);
  }


  @Override
  protected void initializeProcessor(AbstractTentackleProcessor processor, File srcDir) throws MojoFailureException {
    super.initializeProcessor(processor, srcDir);
    ((CheckFeaturesProcessor) processor).setFailOnOrphans(failOnOrphans);
  }

  @Override
  public void executeImpl() throws MojoExecutionException, MojoFailureException {
    try {
      super.executeImpl();
    }
    finally {
      // the errors are logged by the super class, the warnings must be logged even if there are errors
      for (String warning : processor.getWarnings()) {
        getLogger().warn(warning);
      }
    }
  }

  @Override
  public void finishExecute() throws MojoExecutionException {
    int warnings = processor.getWarnings().size() + checkProviders();
    int toggleCount = processor.getToggleCount();
    int featureCount = processor.getFeatureCount();

    String msg = toggleCount + " toggle" + (toggleCount == 1 ? "" : "s") + ", " +
                 featureCount + " feature" + (featureCount == 1 ? "" : "s") + " checked, ";

    List<String> errors = processor.getErrors();
    if (!errors.isEmpty()) {
      // Usually not reached, since the errors reported by the processor fail the build already.
      // However, the compiler drops them if there are too many compilation errors.
      for (String error : errors) {
        getLogger().error(error);
      }
      msg += errors.size() + " errors";
      getLogger().error(msg);
      throw new MojoExecutionException(msg);
    }

    msg += "no errors";
    if (warnings > 0) {
      msg += ", " + warnings + " warning" + (warnings == 1 ? "" : "s");
    }
    getLogger().info(msg);
  }


  /**
   * Checks that the feature providers referred to by the toggles are registered.<br>
   * Since a provider may be available at runtime only, missing providers are logged as warnings.
   *
   * @return the number of warnings
   */
  private int checkProviders() {
    Map<String, List<String>> usages = processor.getProviderUsages();
    if (usages.isEmpty()) {
      return 0;
    }

    Set<String> providerNames = new HashSet<>();
    try {
      // DefaultServiceFinder#createNameMap ignores the finder's classloader: parse the configurations here
      for (Map.Entry<String, ?> entry :
           ServiceFactory.getServiceFinder(getProcessingClassloader(), Constants.MAPPED_SERVICE_PATH)
                         .findServiceConfigurations(FeatureProvider.class.getName()).entrySet()) {
        String configuration = entry.getKey();
        int ndx = StringHelper.indexAnyOf(configuration, ":=");
        if (ndx >= 0) {
          providerNames.add(StringHelper.stripEnclosingDoubleQuotes(
              StringHelper.parseString(configuration.substring(ndx + 1).trim())));
        }
        else {
          getLogger().warn("invalid feature provider configuration '{}' in {}", configuration, entry.getValue());
        }
      }
    }
    catch (TentackleRuntimeException ex) {
      getLogger().warn("cannot determine the feature providers", ex);
      return 1;
    }

    int warnings = 0;
    for (Map.Entry<String, List<String>> entry : usages.entrySet()) {
      String providerName = entry.getKey();
      if (!providerNames.contains(providerName)) {
        List<String> toggles = entry.getValue();
        getLogger().warn("no {} found on the compile classpath for {} toggle{}, e.g. {}; it must be available at runtime",
                         providerName.isEmpty() ? "default feature provider" : "feature provider '" + providerName + "'",
                         toggles.size(), toggles.size() == 1 ? "" : "s", toggles.getFirst());
        warnings++;
      }
    }
    return warnings;
  }

}
