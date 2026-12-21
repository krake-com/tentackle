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
package org.tentackle.fx;

import org.testng.annotations.BeforeMethod;
import org.testng.annotations.Test;

import org.tentackle.fx.bind.FxComponentBinding;

import javafx.beans.property.ReadOnlyBooleanWrapper;
import javafx.scene.Group;
import javafx.scene.Node;
import java.lang.reflect.Proxy;
import java.util.List;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertNull;
import static org.testng.Assert.assertTrue;

/**
 * Tests how the component delegate treats input that cannot be converted to the model's type.<p>
 * Only the delegate is created, no control, so that the tests run without a JavaFX toolkit.
 */
@SuppressWarnings({ "missing-explicit-ctor", "exports" })
public class ConversionFailureDelegateTest {

  private static final String BAD = "bad";
  private static final String BAD_MESSAGE = "invalid value";


  /**
   * A delegate for a component that cannot convert {@link #BAD}.
   */
  private static class TestDelegate extends FxComponentDelegate {

    private final Node node = new Group();
    private final FxComponent component = proxy(FxComponent.class);
    private Object viewObject;
    private int failureCount;         // number of invocations of handleInputFailure
    private int modelToViewCount;     // number of invocations of the model-to-view listener

    @Override
    public FxComponent getComponent() {
      return component;
    }

    @Override
    public Node getNode() {
      return node;
    }

    @Override
    public FxContainer getParentContainer() {
      return null;
    }

    @Override
    public Object getViewObject() {
      return viewObject;
    }

    @Override
    public void setViewObject(Object viewObject) {
      this.viewObject = viewObject;
    }

    @Override
    @SuppressWarnings("unchecked")
    public <V> V getViewValue() {
      // same as the translators do
      if (isErrorTemporary()) {
        setError(null);
      }
      if (BAD.equals(viewObject)) {
        setError(BAD_MESSAGE);
        setErrorTemporary(true);
        throw new FxRuntimeException("conversion failed");
      }
      return (V) viewObject;
    }

    @Override
    protected void handleInputFailure(String msg) {
      super.handleInputFailure(msg);
      failureCount++;
    }

    @Override
    protected ReadOnlyBooleanWrapper createChangeableProperty(boolean changeable) {
      return new ReadOnlyBooleanWrapper(changeable);
    }

    @Override
    protected void updateChangeable(boolean changeable) {
      // nothing to do
    }
  }


  private TestDelegate delegate;
  private Object model;


  @SuppressWarnings("unchecked")
  private static <T> T proxy(Class<T> clazz) {
    return (T) Proxy.newProxyInstance(clazz.getClassLoader(), new Class<?>[] { clazz }, (_, method, _) ->
        method.getReturnType() == boolean.class ? false : null);
  }

  @BeforeMethod
  public void setUp() {
    model = "old";
    delegate = new TestDelegate();
    delegate.setBinding((FxComponentBinding) Proxy.newProxyInstance(
        FxComponentBinding.class.getClassLoader(), new Class<?>[] { FxComponentBinding.class },
        (_, method, args) -> switch (method.getName()) {
          case "getModelValue" -> model;
          case "setModelValue" -> {
            model = args[0];
            yield null;
          }
          case "getViewValue" -> delegate.getViewValue();
          case "setViewValue" -> {
            delegate.setViewObject(args[0]);
            yield null;
          }
          case "validate" -> List.of();
          default -> method.getReturnType() == boolean.class ? false : null;
        }));
    delegate.addModelToViewListener(() -> delegate.modelToViewCount++);
  }


  /**
   * The model keeps its value and the user is sent back to the component, but only once for the same input.
   */
  @Test
  public void testUpdateModel() {
    delegate.setViewObject(BAD);
    delegate.updateModel();
    assertEquals(model, "old");
    assertFalse(delegate.isModelUpdated());
    assertEquals(delegate.getError(), BAD_MESSAGE);
    assertTrue(delegate.isErrorTemporary());
    assertEquals(delegate.failureCount, 1);

    // same input again: the user may leave the component
    delegate.updateModel();
    assertEquals(model, "old");
    assertEquals(delegate.getError(), BAD_MESSAGE);
    assertEquals(delegate.failureCount, 1);

    // corrected
    delegate.setViewObject("new");
    delegate.updateModel();
    assertEquals(model, "new");
    assertNull(delegate.getError());
    assertEquals(delegate.failureCount, 1);
  }

  /**
   * Input that cannot be converted differs from the model: the view must be updated and the listeners invoked.
   */
  @Test
  public void testUpdateViewWithSuppressedListeners() {
    delegate.setListenerSuppressedIfViewUnchanged(true);
    delegate.setViewObject(BAD);
    delegate.updateView();
    assertEquals(delegate.getViewObject(), "old");
    assertEquals(delegate.modelToViewCount, 1);
    assertNull(delegate.getError(), "comparing the values must not leave an error");

    delegate.updateView();    // unchanged
    assertEquals(delegate.modelToViewCount, 1);
  }

}
