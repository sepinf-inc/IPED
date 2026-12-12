/*
	Copyright (c) 2021, Patrick Dalla Bernardina - MIT licence

	This work was almost all based on code downloaded in 30/07/2021 from https://github.com/windycom/leaflet-kml/blob/master/L.KML.js
	which has the Copyright (c) 2011-2015, Pavel Shramov, Bruno Bergot - MIT licence

*/


L.TileLayer = L.TileLayer.include({
	getTileUrl: function(xy) {
		if(this._url.includes('{quad}')){
			digits='';
			i=xy.z-1;
			for (; i > 0; --i) {
				digit = '0';
				mask = 1 << (i - 1);
				if ((xy.x & mask) != 0) {
					digit++;
				}
				if ((xy.y & mask) != 0) {
					digit++;
					digit++;
				}
				digits=digits+digit;
			}
			return this._url.replace('{s}',1).replace('{quad}', digits);
		}else{
			var data = {
				r: L.Browser.retina ? '@2x' : '',
				s: this._getSubdomain(xy),
				x: xy.x,
				y: xy.y,
				z: this._getZoomForUrl()
			};
			if (this._map && !this._map.options.crs.infinite) {
				var invertedY = this._globalTileRange.max.y - xy.y;
				if (this.options.tms) {
					data['y'] = invertedY;
				}
				data['-y'] = invertedY;
			}

			result=L.Util.template(this._url, L.Util.extend(data, this.options));
			return result;
		}
	}
});

L.Control.TilesSrcSelect = L.Control.extend({
	img:null,
	onAdd: function(map){
        return this.img;
	},
	OnRemove: function(map){

	}

});


L.control.tilesSrcSelect = function(img, opts) {
    ctrl = new L.Control.TilesSrcSelect(opts);
	ctrl.img = img;
	return ctrl;
}


function areaCirclePoints(center, radiusMeters) {
	var points = [];
	var previousLongitude;
	var angularDistance = radiusMeters / 6371000;
	var latitude = center.lat * Math.PI / 180;
	var longitude = center.lng * Math.PI / 180;
	for (var i = 0; i < 128; i++) {
		var bearing = 2 * Math.PI * i / 128;
		var pointLatitude = Math.asin(Math.sin(latitude) * Math.cos(angularDistance)
			+ Math.cos(latitude) * Math.sin(angularDistance) * Math.cos(bearing));
		var pointLongitude = longitude + Math.atan2(
			Math.sin(bearing) * Math.sin(angularDistance) * Math.cos(latitude),
			Math.cos(angularDistance) - Math.sin(latitude) * Math.sin(pointLatitude));
		var longitudeDegrees = pointLongitude * 180 / Math.PI;
		while (previousLongitude !== undefined && longitudeDegrees - previousLongitude > 180) {
			longitudeDegrees -= 360;
		}
		while (previousLongitude !== undefined && longitudeDegrees - previousLongitude < -180) {
			longitudeDegrees += 360;
		}
		previousLongitude = longitudeDegrees;
		points.push(L.latLng(pointLatitude * 180 / Math.PI, longitudeDegrees));
	}
	return points;
}

function areaCirclePole(center, radiusMeters) {
	var northDistance = (90 - center.lat) * Math.PI / 180 * 6371000;
	var southDistance = (90 + center.lat) * Math.PI / 180 * 6371000;
	if (radiusMeters >= northDistance) return 'north';
	if (radiusMeters >= southDistance) return 'south';
	return null;
}

function areaCircleShiftedCopies(points, center, map) {
	var world = Math.round((map.getCenter().lng - center.lng) / 360);
	var copies = [];
	for (var shift = world - 1; shift <= world + 1; shift++) {
		copies.push(points.map(function (point) {
			return L.latLng(point.lat, point.lng + shift * 360);
		}));
	}
	return copies;
}

function areaCircleBoundaryPoints(center, radiusMeters) {
	var points = areaCirclePoints(center, radiusMeters);
	var first = points[0];
	var last = points[points.length - 1];
	var closingLongitude = first.lng + 360 * Math.round((last.lng - first.lng) / 360);
	points.push(L.latLng(first.lat, closingLongitude));
	return points;
}

function areaCircleCopies(center, radiusMeters, map, forMask) {
	var points = areaCircleBoundaryPoints(center, radiusMeters);
	var pole = areaCirclePole(center, radiusMeters);
	if (forMask && pole) {
		var capLatitude = pole === 'north' ? 85.0511287798 : -85.0511287798;
		points.push(L.latLng(capLatitude, points[points.length - 1].lng));
		points.push(L.latLng(capLatitude, points[0].lng));
	}
	return areaCircleShiftedCopies(points, center, map);
}

function areaCircleOutsideCopies(center, radiusMeters, map) {
	var pole = areaCirclePole(center, radiusMeters);
	if (!pole) return null;
	var points = areaCircleBoundaryPoints(center, radiusMeters);
	var oppositeLatitude = pole === 'north' ? -85.0511287798 : 85.0511287798;
	points.push(L.latLng(oppositeLatitude, points[points.length - 1].lng));
	points.push(L.latLng(oppositeLatitude, points[0].lng));
	return areaCircleShiftedCopies(points, center, map);
}

function areaCircleLayer(center, radiusMeters, map, options) {
	var layers = areaCircleCopies(center, radiusMeters, map).map(function (points) {
		return L.polyline(points, options);
	});
	var group = L.featureGroup(layers);
	group._circleCenter = center;
	group._circleRadius = radiusMeters;
	return group;
}

L.IPEDMap = L.Map.extend({
	boxSelect: null,
	initialize:function(id, options){
		L.Map.prototype.initialize.apply(this, [id, options]);
		this.createPane('areaFilterPane');
		this.getPane('areaFilterPane').style.zIndex = 650;
		this._areaFilterOverlays = {};
		this.boxSelect = new BoxSelect(this, this._processBoxSelect.bind(this));
		this.on('move zoom resize', this._updateAreaFilterOverlays, this);
	},
	openAreaSelection: function (type) {
		this._openAreaMenu(type, null);
	},
	_processBoxSelect: function (boxselect) {
		this._openAreaMenu(boxselect.type, boxselect);
	},
	_openAreaMenu: function (type, boxselect) {
		var map = this;
		var bounds = null;
		var center = null;
		var radiusMeters = 0;
		if (boxselect && type === 'box') {
			bounds = new L.LatLngBounds(
				map.containerPointToLatLng(boxselect._startPoint),
				map.containerPointToLatLng(boxselect._point));
		} else if (boxselect) {
			center = map.containerPointToLatLng(boxselect._startPoint);
			radiusMeters = center.distanceTo(map.containerPointToLatLng(boxselect._point));
		}

		var menu = document.createElement('div');
		menu.className = 'area-selection-menu';
		function centerAreaPopup() {
			if (!menu.popup || !menu.popup.getElement()) return;
			menu.popup.update();
			var mapRect = map.getContainer().getBoundingClientRect();
			var popupRect = menu.popup.getElement().getBoundingClientRect();
			var horizontal = mapRect.left + mapRect.width / 2 - popupRect.left - popupRect.width / 2;
			var vertical = mapRect.top + mapRect.height / 2 - popupRect.top - popupRect.height / 2;
			menu.popup.options.offset = L.point(menu.popup.options.offset).add(L.point(horizontal, vertical));
			menu.popup.update();
		}
		var fields = {};
		function addField(key, value) {
			var label = document.createElement('label');
			label.textContent = window.app.getAreaMenuTextBF(key);
			var input = document.createElement('input');
			input.type = 'text';
			input.value = value;
			label.appendChild(input);
			menu.appendChild(label);
			var error = document.createElement('div');
			error.className = 'area-selection-error';
			error.setAttribute('role', 'alert');
			menu.appendChild(error);
			input.addEventListener('input', function () {
				error.textContent = '';
				input.removeAttribute('aria-invalid');
			});
			input._areaError = error;
			fields[key] = input;
		}
		if (type === 'box') {
			addField('southLatitude', bounds ? bounds.getSouth().toFixed(6) : '');
			addField('westLongitude', bounds ? bounds.getWest().toFixed(6) : '');
			addField('northLatitude', bounds ? bounds.getNorth().toFixed(6) : '');
			addField('eastLongitude', bounds ? bounds.getEast().toFixed(6) : '');
		} else {
			addField('centerLatitude', center ? center.lat.toFixed(6) : '');
			addField('centerLongitude', center ? center.lng.toFixed(6) : '');
			addField('distanceMeters', center ? radiusMeters.toFixed(2) : '');
		}
		function showFieldError(key) {
			fields[key]._areaError.textContent = window.app.getAreaMenuTextBF('invalidAreaValue');
			fields[key].setAttribute('aria-invalid', 'true');
			centerAreaPopup();
			fields[key].focus();
			throw new Error('Invalid area value');
		}
		function readField(key, min, max) {
			var value = Number(fields[key].value.trim().replace(',', '.'));
			if (!isFinite(value) || fields[key].value.trim() === '' || value < min || value > max) {
				showFieldError(key);
			}
			return value;
		}
		function editedArea() {
			if (type === 'box') {
				var south = readField('southLatitude', -90, 90);
				var west = readField('westLongitude', -180, 180);
				var north = readField('northLatitude', -90, 90);
				var east = readField('eastLongitude', -180, 180);
				if (south >= north) {
					showFieldError('northLatitude');
				}
				if (west >= east) {
					showFieldError('eastLongitude');
				}
				return { bounds: L.latLngBounds([south, west], [north, east]) };
			}
			var latitude = readField('centerLatitude', -90, 90);
			var longitude = readField('centerLongitude', -180, 180);
			var distance = readField('distanceMeters', 0, 20000000);
			if (distance <= 0) {
				showFieldError('distanceMeters');
			}
			return { center: L.latLng(latitude, longitude), radiusMeters: distance };
		}
		menu.popup = L.popup({ closeButton: true, autoClose: true, autoPan: false,
			className: 'area-selection-popup' })
			.setLatLng(map.getCenter())
			.setContent(menu);
		var drawButton = document.createElement('button');
		drawButton.type = 'button';
		drawButton.className = 'area-selection-draw-button';
		drawButton.title = window.app.getAreaMenuTextBF('selectOnMap');
		drawButton.setAttribute('aria-label', drawButton.title);
		drawButton.innerHTML = '<svg viewBox="0 0 24 24" width="18" height="18" aria-hidden="true">'
			+ '<path d="M3 3h7M14 3h7v7M21 14v7h-7M10 21H3v-7M3 10V3M12 7v10M7 12h10"'
			+ ' fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round"/></svg>';
		var drawText = document.createElement('span');
		drawText.textContent = drawButton.title;
		drawButton.appendChild(drawText);
		L.DomEvent.on(drawButton, 'click', L.DomEvent.stop);
		L.DomEvent.on(drawButton, 'click', function () {
			map.closePopup();
			map.boxSelect.setType(type);
			map.boxSelect.enable();
		});
		menu.appendChild(drawButton);
		var actions = [
			['select', window.app.getAreaMenuTextBF('selectItemsInArea'), false],
			['mark', window.app.getAreaMenuTextBF('markItemsInArea'), false],
			['filter', window.app.getAreaMenuTextBF('createAreaFilter'), false]
		];

        actions.forEach(function (action) {
			var button = document.createElement('button');
			button.type = 'button';
			button.textContent = action[1];

            L.DomEvent.on(button, 'click', L.DomEvent.stop);
			L.DomEvent.on(button, 'click', function () {
                var area;
                try {
					Object.keys(fields).forEach(function (key) {
						fields[key]._areaError.textContent = '';
						fields[key].removeAttribute('aria-invalid');
					});
                    area = editedArea();
                } catch (e) {
                    return;
                }
                menu.popup.selectedAction = action;

                if (menu.popup.selectedAction[0] === 'select') {
					if (type === 'box') {
						track.selecionaMarcadorBounds(area.bounds);
					} else {
						track.selecionaMarcadorCircle(area.center, area.radiusMeters);
					}
					map.closePopup();
				} else if (menu.popup.selectedAction[0] === 'mark') {
					if (type === 'box') {
						track.marcarMarcadorBounds(area.bounds);
					} else {
						track.marcarMarcadorCircle(area.center, area.radiusMeters);
					}
					map.closePopup();
				} else if (menu.popup.selectedAction[0] === 'filter') {
                    try{
                        if (type === 'box') {
                            window.app.createBoundsAreaFilterBF(
                                area.bounds.getSouth(), area.bounds.getWest(), area.bounds.getNorth(), area.bounds.getEast());
                            const rectangle = L.rectangle(area.bounds, {
                                color: "#2563eb",
                                weight: 2,
                                fill: false
                            }).addTo(map);

                            menu.popup.filterMask = track.shadeOutside(map, rectangle);
                        } else {
                            window.app.createRadiusAreaFilterBF(area.center.lat, area.center.lng, area.radiusMeters);

                            const circle = areaCircleLayer(area.center, area.radiusMeters, map, {
                                fill: false
                            }).addTo(map);

                            menu.popup.filterMask = track.shadeOutside(map, circle);
                        }
                        menu.popup.selectedAction[2]=true;

                    }catch(e){
                        alert(e);
                    }finally{
        				map.closePopup();
                    }
                }
			});
			menu.appendChild(button);
		});

		L.DomEvent.disableClickPropagation(menu);
		function cancelAreaPopup(event) {
			if (event.key === 'Escape' || event.keyCode === 27) {
				L.DomEvent.stop(event);
				map.closePopup();
			}
		}
		L.DomEvent.on(document, 'keydown', cancelAreaPopup);
		function recenterAreaPopup() {
			menu.popup.setLatLng(map.getCenter());
			centerAreaPopup();
		}
		map.on('moveend resize', recenterAreaPopup);

        menu.popup.on('remove', function () {
			L.DomEvent.off(document, 'keydown', cancelAreaPopup);
			map.off('moveend resize', recenterAreaPopup);
            if (boxselect && boxselect._rectangle) {
                map.removeLayer(boxselect._rectangle);
                boxselect._rectangle = null;
            }
            if (boxselect && boxselect._circle) {
                map.removeLayer(boxselect._circle);
                boxselect._circle = null;
            }

            if (menu.popup.selectedAction
                && menu.popup.selectedAction[0] === 'filter'
                && menu.popup.selectedAction[2] === true
                ) {
                if(track.selectedBoxFilterOverlay){
                    track.selectedBoxFilterOverlay.remove();
                }
                track.selectedBoxFilterOverlay = menu.popup.filterMask;
            }
		});

		menu.popup.openOn(map);
		centerAreaPopup();
    },
	setAreaFilterOverlay: function (id, shape, first, second, third, fourth, radiusMeters, visible) {
		var overlay = this._areaFilterOverlays[id];
		if (!overlay) {
			overlay = L.DomUtil.create('div', 'leaflet-area-filter-mask', this.getPane('areaFilterPane'));
			overlay.style.display = 'none';
			overlay._shape = shape;
			overlay._coordinates = [first, second, third, fourth];
			overlay._radiusMeters = radiusMeters;
			this._areaFilterOverlays[id] = overlay;
		}
		overlay._shape = shape;
		overlay._coordinates = [first, second, third, fourth];
		overlay._radiusMeters = radiusMeters;
		overlay.style.display = visible ? 'block' : 'none';
		if (overlay._outline) {
			this.removeLayer(overlay._outline);
			overlay._outline = null;
		}
		if (visible) {
			var area = shape === 'bounds'
				? L.rectangle([[first, second], [third, fourth]], { color: '#2563eb', weight: 2, fill: false, interactive: false })
				: areaCircleLayer(L.latLng(first, second), radiusMeters, this, { color: '#2563eb', weight: 2, fill: false, interactive: false });
			overlay._outline = area.addTo(this);
			overlay._outlineWorld = Math.round((this.getCenter().lng - second) / 360);
			if (typeof track !== 'undefined' && track && track.markersCount() === 0) {
				this.fitBounds(shape === 'bounds' ? area.getBounds()
					: L.latLngBounds(areaCircleCopies(L.latLng(first, second), radiusMeters, this, true)[1]));
			}
		}
		this._updateAreaFilterOverlay(overlay);
	},
	hideAreaFilterOverlay: function (id) {
		var overlay = this._areaFilterOverlays[id];
		if (overlay) {
			overlay.style.display = 'none';
			if (overlay._outline) {
				this.removeLayer(overlay._outline);
				overlay._outline = null;
			}
		}
	},
	_updateAreaFilterOverlays: function () {
		for (var id in this._areaFilterOverlays) {
			this._updateAreaFilterOverlay(this._areaFilterOverlays[id]);
		}
	},
	_updateAreaFilterOverlay: function (overlay) {
		if (!overlay || overlay.style.display === 'none') {
			return;
		}
		var size = this.getSize();
		var width = Math.max(1, Math.ceil(size.x));
		var height = Math.max(1, Math.ceil(size.y));
		overlay.style.width = width + 'px';
		overlay.style.height = height + 'px';
		L.DomUtil.setPosition(overlay, this.containerPointToLayerPoint([0, 0]));
		var path = 'M0 0 H' + width + ' V' + height + ' H0 Z ';
		var fillRule = 'evenodd';
		if (overlay._shape === 'bounds') {
			var coords = overlay._coordinates;
			var northWest = this.latLngToContainerPoint([coords[2], coords[1]]);
			var southEast = this.latLngToContainerPoint([coords[0], coords[3]]);
			path += 'M' + northWest.x + ' ' + northWest.y + ' L' + southEast.x + ' ' + northWest.y
				+ ' L' + southEast.x + ' ' + southEast.y + ' L' + northWest.x + ' ' + southEast.y + ' Z';
		} else {
			var center = L.latLng(overlay._coordinates[0], overlay._coordinates[1]);
			var radius = overlay._radiusMeters;
			var world = Math.round((this.getCenter().lng - center.lng) / 360);
			if (overlay._outline && overlay._outlineWorld !== world) {
				var outlineCopies = areaCircleCopies(center, radius, this);
				overlay._outline.getLayers().forEach(function (layer, index) {
					layer.setLatLngs(outlineCopies[index]);
				});
				overlay._outlineWorld = world;
			}
			var outsideCopies = areaCircleOutsideCopies(center, radius, this);
			var copies = outsideCopies || areaCircleCopies(center, radius, this, true);
			if (outsideCopies) {
				path = '';
				fillRule = 'nonzero';
			}
			for (var copy = 0; copy < copies.length; copy++) {
				var points = copies[copy];
				for (var i = 0; i < points.length; i++) {
					var point = this.latLngToContainerPoint(points[i]);
					path += (i === 0 ? 'M' : ' L') + point.x + ' ' + point.y;
				}
				path += ' Z ';
			}
		}
		var svg = '<svg xmlns="http://www.w3.org/2000/svg" width="' + width + '" height="' + height
			+ '" viewBox="0 0 ' + width + ' ' + height + '"><path d="' + path
			+ '" fill="white" fill-rule="' + fillRule + '"/></svg>';
		var mask = 'url("data:image/svg+xml,' + encodeURIComponent(svg) + '")';
		overlay.style.webkitMaskImage = mask;
		overlay.style.maskImage = mask;
	},
	_draggableMoved: function (obj) {
		obj = obj.dragging && obj.dragging.enabled() ? obj : this;
		return (obj.dragging && obj.dragging.moved()) || (this.boxZoom && this.boxZoom.moved()) || (this.boxSelect && this.boxSelect.moved());
	},
	activateAreaDrag:function(){
		this.openAreaSelection('box');
	},
	activateRadiusDrag:function(){
		this.openAreaSelection('circle');
	},
	panBy:function(offset, options){
		if(!this.boxSelect._enabled){
			L.Map.prototype.panBy.apply(this, [offset, options]);
		}
	},
	_onPanTransitionEnd:function(){
		L.Map.prototype._onPanTransitionEnd.apply(this);
	}
});


BoxSelect = L.Handler.extend({
	initialize: function (map, onBoxSelectFinished) {
		this._map = map;
		this.onBoxSelectFinished = onBoxSelectFinished;
		this._container = map._container;
		this._pane = map._panes.overlayPane;
		this._resetStateTimeout = 0;
		this.type='box';
		map.on('unload', this._destroy, this);
	},
	setType:function (t){
		this.type=t;
	},
	addHooks: function () {
		L.DomUtil.disableTextSelection();
		L.DomUtil.disableImageDrag();
		L.DomUtil.addClass(this._container, 'leaflet-crosshair');
		L.DomEvent.on(this._container, 'click', this._onClick, this);
		L.DomEvent.on(document, 'keydown', this._onKeyDown, this);
	},

	removeHooks: function () {
		L.DomEvent.off(this._container, 'click', this._onClick, this);
		L.DomEvent.off(document, 'keydown', this._onKeyDown, this);
		L.DomUtil.removeClass(this._container, 'leaflet-crosshair');
	},

	moved: function () {
		return this._moved;
	},

	_destroy: function () {
		L.DomUtil.remove(this._pane);
		delete this._pane;
	},

	_resetState: function () {
		this._resetStateTimeout = 0;
		this._moved = false;
	},

	_clearDeferredResetState: function () {
		if (this._resetStateTimeout !== 0) {
			clearTimeout(this._resetStateTimeout);
			this._resetStateTimeout = 0;
		}
	},

	moving:false,

	_onClick:function(e){
		if(!this.moving){
			this.moving=true;
			e.preventDefault();
			e.stopPropagation();
			this._clearDeferredResetState();
			this._resetState();

			this._startPoint = this._map.mouseEventToContainerPoint(e);

			L.DomEvent.on(document, {
				contextmenu: L.DomEvent.stop,
				mousemove: this._onMouseMove,
				mouseup: this._onMouseUp
			}, this);
		}
	},
	_onMouseMove: function (e) {
		if(this.moving){
			if (!this._moved) {
				this._moved = true;

			}

			this._point = this._map.mouseEventToContainerPoint(e);


			if(this.type=='box'){
				var bounds = L.latLngBounds(
					this._map.containerPointToLatLng(this._startPoint),
					this._map.containerPointToLatLng(this._point));
				if (this._rectangle) {
					this._rectangle.setBounds(bounds);
				} else {
					this._rectangle = L.rectangle(bounds, { color: '#38f', weight: 2, fill: false, interactive: false }).addTo(this._map);
				}
			}else{
				var center = this._map.containerPointToLatLng(this._startPoint);
				var radiusMeters = center.distanceTo(this._map.containerPointToLatLng(this._point));
				if (this._circle) {
					var copies = areaCircleCopies(center, radiusMeters, this._map);
					this._circle.getLayers().forEach(function (layer, index) {
						layer.setLatLngs(copies[index]);
					});
				} else {
					this._circle = areaCircleLayer(center, radiusMeters, this._map,
						{ color: '#38f', weight: 2, fill: false, interactive: false }).addTo(this._map);
				}
				if (!this._distanceLabel) {
					this._distanceLabel = L.DomUtil.create('div', 'area-selection-distance', this._container);
				}
				this._distanceLabel.textContent = window.app.getAreaMenuTextBF('distanceMeters') + ': ' + radiusMeters.toFixed(2);
				var mapSize = this._map.getSize();
				var labelX = this._point.x + 12;
				var labelY = this._point.y + 12;
				if (labelX + this._distanceLabel.offsetWidth > mapSize.x) {
					labelX = this._point.x - this._distanceLabel.offsetWidth - 12;
				}
				if (labelY + this._distanceLabel.offsetHeight > mapSize.y) {
					labelY = this._point.y - this._distanceLabel.offsetHeight - 12;
				}
				L.DomUtil.setPosition(this._distanceLabel, L.point(labelX, labelY));
			}
		}
	},

	_finish: function (keepSelection) {
		if (this._moved) {
			if (this._rectangle && !keepSelection) {
				this._map.removeLayer(this._rectangle);
				this._rectangle = null;
			}
			if (this._circle && !keepSelection) {
				this._map.removeLayer(this._circle);
				this._circle = null;
			}
			if (this._distanceLabel) {
				L.DomUtil.remove(this._distanceLabel);
				this._distanceLabel = null;
			}
			L.DomUtil.removeClass(this._container, 'leaflet-crosshair');
		}

		L.DomUtil.enableTextSelection();
		L.DomUtil.enableImageDrag();

		L.DomEvent.off(document, {
			contextmenu: L.DomEvent.stop,
			mousemove: this._onMouseMove,
			mouseup: this._onMouseUp
		}, this);

		this.disable();
	},

	_onMouseUp: function (e) {
		this.moving=false;
		this._finish(true);

		if (!this._moved) { return; }
		// Postpone to next JS tick so internal click event handling
		// still see it as "moved".
		this._clearDeferredResetState();
		this._resetStateTimeout = setTimeout(L.Util.bind(this._resetState, this), 0);

		this.onBoxSelectFinished(this);
	},

	_onKeyDown: function (e) {
		if (e.key === 'Escape' || e.keyCode === 27) {
			L.DomEvent.stop(e);
			this.moving = false;
			this._finish();
			this._clearDeferredResetState();
			this._resetState();
		}
	}

});

L.KML = L.MarkerClusterGroup.extend({
	tourOrder:'none',
	resolveFullyLoaded: null,
    fullyLoaded: null,
    afterFullyLoadedEvent: null,
	onFullyLoaded: null,
    nextlinestyle: {color: 'blue', weight: 3},
    trackLineStyle: {color: 'green', weight:3, smoothFactor:4},
    previouslinestyle: {color: 'red', weight: 3},
    geoJSONLayers: [],
	initialize: function (kml, kmlOptions) {
		L.MarkerClusterGroup.prototype.initialize.call(this,kmlOptions);
		this._kml = kml;
		this._layers = {};
		this._kmlOptions = kmlOptions;
		this.fullyLoaded = new Promise((resolve, reject) => {this.resolveFullyLoaded = resolve});
		this.afterFullyLoadedEvent = this.fullyLoaded.then((track)=>{
            if(track.onFullyLoaded){
                track.onFullyLoaded();
            }
        });
		if (kml) {
			this.addKML(kml, kmlOptions);
		}
	},
    drawFeature(json){
        let l = L.geoJSON(json);
        this.geoJSONLayers.push(l);
        this.addLayer(l);

        this._map.fitBounds(l.getBounds());
    },
    hideLastFeature(json){
        while(this.geoJSONLayers.length>0){
            if(this!=this.geoJSONLayers[0]){
		this.removeLayer(this.geoJSONLayers[0]);
            }
            this.geoJSONLayers.shift();//remove first item from array
        }
    },
	markersCount: function(){
        try{
            return this.visibleMarkerCoords.length;
        }catch(e){
            alert(e);
        }
	},
	selecionaMarcadorBounds: function (bounds){
		mids=[];
    	for (var ind in this.markers){
			var m = this.markers[ind];
			if(bounds.contains(m.getLatLng())){
   				mids.push(m.id);
				m.selected='true';
				m.atualizaIcone();
			}
    	}
		window.app.selectMarkerBF(mids);
	},
	marcarMarcadorBounds: function (bounds) {
		var mids = [];
		for (var ind in this.markers) {
			var marker = this.markers[ind];
			if (bounds.contains(marker.getLatLng())) {
				mids.push(marker.id);
			}
		}
		this.checkMarcador(mids, 'true', true);
	},
	selecionaMarcadorCircle: function (center, distanceMeters){
		mids=[];
    	for (var ind in this.markers){
			var m = this.markers[ind];

			if (center.distanceTo(m.getLatLng()) < distanceMeters) {
   				mids.push(m.id);
				m.selected='true';
				m.atualizaIcone();
			}
    	}
		window.app.selectMarkerBF(mids);
	},
	marcarMarcadorCircle: function (center, distanceMeters) {
		var mids = [];
		for (var ind in this.markers) {
			var marker = this.markers[ind];
			if (center.distanceTo(marker.getLatLng()) < distanceMeters) {
				mids.push(marker.id);
			}
		}
		this.checkMarcador(mids, 'true', true);
	},
    selecionaMarcador: function (id, b){
        selecionaMarcador(id, b, true);
    },
    selecionaMarcador: function (id, b, notify){
        for(i=0;i<id.length;i++){
            mark=this.markers[id[i]];
            if(b=='true'){
                mark.selected='true';
                //mark.showDirectionLines();
                this.selectedPlacemarks.push(mark);
            }else{
                mark.selected='false';
                mark.hideDirectionLines();
                let i = this.selectedPlacemarks.indexOf(mark);
                if(i>-1){
                    this.selectedPlacemarks.splice(i,1);
                }
            }
            mark.atualizaIcone();
            if(notify){
                mark.onClick();
            }
        }
    },
    checkMarcador: function (id, b, notify){
            for(i=0;i<id.length;i++){
                mark=this.markers[id[i]];
                if(b=='true'){
                    mark.checked='true';
                }else{
                    mark.checked='false';
                }
                mark.atualizaIcone();
            }
			if (notify && id.length > 0) {
				window.app.checkMarkersBF(id, b === 'true');
			}
    },
	marca: function (id, b){
        try{
            let marker_checkbox = document.getElementById('marker_checkbox_'+this.id)
            if(b=='true'){
                this.markers[id].checked='true';
                if(marker_checkbox){
                    marker_checkbox.checked=true;
                }
            }else{
                this.markers[id].checked='false';
                if(marker_checkbox){
                    marker_checkbox.checked=false;
                }
            }
            this.markers[id].atualizaIcone();
        }catch(e){
            alert(e);
        }
	},
	minlat:0,
	minlongit:0,
	maxlat:0,
	maxlingit:0,
	orderPromise:null,

    viewAll: function(){
        var corner1 = L.latLng(this.minlat, this.minlongit);
        var corner2 = L.latLng(this.maxlat, this.maxlongit);
        var bounds = L.latLngBounds(corner1, corner2);
        var target = this._map._getBoundsCenterZoom(bounds, map.options);
        var zoom = this._map._zoom;
        zoom = target.zoom;
        this._map.setView(target.center, zoom, map.option);
	},

    setAllRange: function(minlongit, minlat, maxlongit, maxlat){
        this.minlongit = minlongit;
        this.minlat = minlat;
        this.maxlongit = maxlongit;
        this.maxlat=maxlat;
        this.viewAll();
    },
    centralizaMarcador: function(m){
        this._map.setView(m.getLatLng());
    },
	centralizaMarcadores: function(ms){
    	if(ms.length>0){
    		var fg = new L.featureGroup(ms);
			bounds = L.latLngBounds(fg.getBounds());
			var target = this._map._getBoundsCenterZoom(bounds, map.options);
			var zoom = this._map._zoom;
			if(target.zoom < zoom){
				zoom = target.zoom;
			}
			if(ms.length>1){
                map.fitBounds(fg.getBounds());
            }else{
                this.centralizaMarcador(ms[0]);
            }
    	}
	},
    centralizaSelecao: function(){
		this.centralizaMarcadores(this.selectedPlacemarks);
    },

	styles:[],
	markers:[],
    markerCoords:[],
    visibleMarkerCoords:[],
	layers:[],
	pathsVisible:false,
	lastVisibleTrack:null,

	createPaths: function () {
        if(this.paths){
            return new Promise((resolve, reject)=>{resolve();});
        }else{
            return this.fullyLoaded.then((track)=>{
                try{
                    this.paths = new L.Polyline(this.visibleMarkerCoords, {
                        color: 'red',
                        weight: 3,
                        opacity: 1,
                        smoothFactor: 1
                    });
                    this.paths.arrowheads({
                          size: '18px',
                          fill: true,
                          yawn: 25,
                          frequency: 'allvertices'
                    });
                }catch(e){
                    alert(e);
                }
           });
        }
    },

    tooglePaths: function (){
        if(this.pathsVisible){
            this.removeLayer(this.paths);
            this.pathsVisible=false;
        }else{
            this.createPaths().then(()=>{
                this.addLayer(this.paths);
                this.pathsVisible=true;
            });
        }
    },

	addKML: function (xml, kmlOptions) {
		layers = this.parseKML(xml, kmlOptions);
		if (!layers || !layers.length) return;
		for (var i = 0; i < layers.length; i++) {
			this.fire('addlayer', {
				layer: layers[i]
			});
			this.addLayer(layers[i]);
		}
		this.latLngs = this.getLatLngs(xml);
		this.fire('loaded');
	},

	latLngs: [],

    parseStylesFromXmlString: function (xmlString, kmlOptions) {
        let parser = new DOMParser();
        let xmldoc = parser.parseFromString(xmlString, 'text/xml');
        this.styles = this.parseStyles(xmldoc, kmlOptions);
    },

	parseKML: function (xml, kmlOptions) {
		styles = this.parseStyles(xml, kmlOptions);
		style = styles;
		this.parseStyleMap(xml, style);
		var el = xml.getElementsByTagName('Folder');
		var layers = [], l;
		for (var i = 0; i < el.length; i++) {
			if (!this._check_folder(el[i])) { continue; }
			l = this.parseFolder(el[i], style);
			if (l) {
				layers.push(l);
			}
		}
		el = xml.getElementsByTagName('Placemark');
        if(el){
            for (var j = 0; j < el.length; j++) {
                if (!this._check_folder(el[j])) { continue; }
                l = this.parsePlacemark(el[j], xml, style);
                if (l) { layers.push(l); }
            }
        }
		el = xml.getElementsByTagName('gx:Tour');
		if(el.length>0){
            this.tourOrder=el[0].getElementsByTagName('name')[0].childNodes[0].nodeValue;
        }

		el = xml.getElementsByTagName('GroundOverlay');
        for (var k = 0; k < el.length; k++) {
            l = this.parseGroundOverlay(el[k]);
            if (l) { layers.push(l); }
        }
		return layers;
	},

	// Return false if e's first parent Folder is not [folder]
	// - returns true if no parent Folders
	_check_folder: function (e, folder) {
		e = e.parentNode;
		while (e && e.tagName !== 'Folder')
		{
			e = e.parentNode;
		}
		return !e || e === folder;
	},

	parseStyles: function (xml, kmlOptions) {
		var stylesTmp = {};
		var sl = xml.getElementsByTagName('Style');
		for (var i=0, len=sl.length; i<len; i++) {
			var style = this.parseStyle(sl[i], kmlOptions);
			if (style) {
				var styleName = '#' + style.id;
				stylesTmp[styleName] = style;
			}
		}
		return stylesTmp;
	},

	parseStyle: function (xml, kmlOptions) {
		var style = {}, poptions = {}, ioptions = {}, el, id;

		var attributes = {color: true, width: true, Icon: true, href: true, hotSpot: true};

		function _parse (xml) {
			var options = {};
			for (var i = 0; i < xml.childNodes.length; i++) {
				var e = xml.childNodes[i];
				var key = e.tagName;
				if (!attributes[key]) { continue; }
				if (key === 'hotSpot')
				{
					for (var j = 0; j < e.attributes.length; j++) {
						options[e.attributes[j].name] = e.attributes[j].nodeValue;
					}
				} else {
					var value = e.childNodes[0].nodeValue;
					if (key === 'color') {
						options.opacity = parseInt(value.substring(0, 2), 16) / 255.0;
						options.color = '#' + value.substring(6, 8) + value.substring(4, 6) + value.substring(2, 4);
					} else if (key === 'width') {
						options.weight = parseInt(value);
					} else if (key === 'Icon') {
						ioptions = _parse(e);
						if (ioptions.href) { options.href = ioptions.href; }
					} else if (key === 'href') {
						options.href = value;
					}
				}
			}
			return options;
		}

		el = xml.getElementsByTagName('LineStyle');
		if (el && el[0]) { style = _parse(el[0]); }
		el = xml.getElementsByTagName('PolyStyle');
		if (el && el[0]) { poptions = _parse(el[0]); }
		if (poptions.color) { style.fillColor = poptions.color; }
		if (poptions.opacity) { style.fillOpacity = poptions.opacity; }
		el = xml.getElementsByTagName('IconStyle');
		if (el && el[0]) { ioptions = _parse(el[0]); }
		if (ioptions.href) {
			var iconOptions = {
				iconUrl: ioptions.href,
				shadowUrl: null,
				anchorRef: {x: ioptions.x, y: ioptions.y},
				anchorType:	{x: ioptions.xunits, y: ioptions.yunits}
			};

			if (typeof kmlOptions === "object" && typeof kmlOptions.iconOptions === "object") {
				L.Util.extend(iconOptions, kmlOptions.iconOptions);
			}

			style.icon = new L.KMLIcon(iconOptions);
		}

		id = xml.getAttribute('id');
		if (id && style) {
			style.id = id;
		}

		return style;
	},

	parseStyleMap: function (xml, existingStyles) {
		var sl = xml.getElementsByTagName('StyleMap');

		for (var i = 0; i < sl.length; i++) {
			var e = sl[i], el;
			var smKey, smStyleUrl;

			el = e.getElementsByTagName('key');
			if (el && el[0]) { smKey = el[0].textContent; }
			el = e.getElementsByTagName('styleUrl');
			if (el && el[0]) { smStyleUrl = el[0].textContent; }

			if (smKey === 'normal')
			{
				existingStyles['#' + e.getAttribute('id')] = existingStyles[smStyleUrl];
			}
		}

		return;
	},

	parseFolder: function (xml, style) {
		var el, layers = [], l;
		el = xml.getElementsByTagName('Folder');
		for (var i = 0; i < el.length; i++) {
			if (!this._check_folder(el[i], xml)) { continue; }
			l = this.parseFolder(el[i], style);
			if (l) { layers.push(l); }
		}
		el = xml.getElementsByTagName('Placemark');
		for (var j = 0; j < el.length; j++) {
			if (!this._check_folder(el[j], xml)) { continue; }
			l = this.parsePlacemark(el[j], xml, style);
			if (l) { layers.push(l); }
		}
		el = xml.getElementsByTagName('GroundOverlay');
		for (var k = 0; k < el.length; k++) {
			if (!this._check_folder(el[k], xml)) { continue; }
			l = this.parseGroundOverlay(el[k]);
			if (l) { layers.push(l); }
		}
		if (!layers.length) { return; }
		if (layers.length === 1) {
			l = layers[0];
		} else {
			l = new L.FeatureGroup(layers);
		}
		el = xml.getElementsByTagName('name');
		if (el.length && el[0].childNodes.length) {
			l.options.name = el[0].childNodes[0].nodeValue;
		}
		return l;
	},
    clearSelectedAreaFilterOverlay: function () {
        if (this.selectedBoxFilterOverlay) {
            this.selectedBoxFilterOverlay.remove();
            this.selectedBoxFilterOverlay = null;
        }
    },
    shadeOutside: function (map, area) {
        const overlay = L.DomUtil.create("div", "", map.getPane('areaFilterPane'));
        Object.assign(overlay.style, {
            position: "absolute",
            pointerEvents: "none",
            background: "rgba(255, 255, 255, 0.65)",
            backdropFilter: "blur(10px)"
        });

        function update() {
            const { x: width, y: height } = map.getSize();
            overlay.style.width = width + 'px';
            overlay.style.height = height + 'px';
            L.DomUtil.setPosition(overlay, map.containerPointToLayerPoint([0, 0]));
            const viewport = `M 0 0 H ${width} V ${height} H 0 Z`;
            let hole;

            const outsideRings = area._circleCenter
                ? areaCircleOutsideCopies(area._circleCenter, area._circleRadius, map)
                : null;
            const rings = outsideRings || (area._circleCenter
                ? areaCircleCopies(area._circleCenter, area._circleRadius, map, true)
                : [area.getLatLngs()[0]]);
            hole = rings.map(vertices => {
                const points = vertices.map(latLng => {
                    const { x, y } = map.latLngToContainerPoint(latLng);
                    return `${x} ${y}`;
                });
                return `M ${points.join(" L ")} Z`;
            }).join(' ');

            const path = `${outsideRings ? '' : viewport} ${hole}`.replace(/\s+/g, " ").trim();
            overlay.style.clipPath = outsideRings ? `path("${path}")` : `path(evenodd, "${path}")`;

        }

        update();
        map.on("move zoom zoomend resize", update);
        area.on("move", update);

        return {
            update,
            remove() {
                map.off("move zoom zoomend resize", update);
                area.off("move", update);
                area.remove();
                overlay.remove();
            }
        };
    },
    msAddPlacemark:[],
    selectedPlacemarks:[],
    lastAddedPlacemark: null,
    addpromises:[],
    visibleLayer:null,
    orderedVisiblePlacemarks:[],
    placemarks:[],
    placemarkIndexes:[],

    deselectAll:function (){
        while(this.selectedPlacemarks.length>0){
            if(this!=this.selectedPlacemarks[0]){
                this.selectedPlacemarks[0].selected=false;
                this.selectedPlacemarks[0].hideDirectionLines();
                this.selectedPlacemarks[0].hideTrack();
                this.selectedPlacemarks[0].atualizaIcone();
            }
            this.selectedPlacemarks.shift();//remove first item from array
        }
    },
    updateLeadMarker(marker){
        if(this.curMark){
            this.curMark.hideDirectionLines();
        }
        if(this.curMark!=this.markers[marker]){
            //this.markers[marker].showDirectionLines();
        }
        this.curMark = this.markers[marker];
    },

    highlight: function(mark){
        mark.selected='true';
        this.selectedPlacemarks.push(mark);
    },

    unhighlight: function(mark){
        mark.selected='false';
        mark.hideDirectionLines();
        let i = this.selectedPlacemarks.indexOf(mark);
        if(i>-1){
            this.selectedPlacemarks.splice(i,1);
        }
    },

    addPlacemark: function (id, name, descr, lat, long, checked, selected, options) {
        var m = new L.KMLMarker(new L.LatLng(lat, long), options);
        m.id=id;
        m.styles = this.styles;
        if(checked){
            m.checked='true';
        }else{
            m.checked='false';
        }
        m.selected=selected;
        m.name = name;
        m.descr = descr;
        checkedstr='';
        if(checked){
            checkedstr='checked';
        }
        m.bindPopup('<input type="checkbox" id="marker_checkbox_'+id+'"  '+checkedstr+' value=""  onclick="L.checkMarker(window.clickedMark.id)"/><h2>' + m.name + '</h2>' + m.descr, { className: 'kml-popup'});
        this.popupOpened=false;
        m.styleUrl='#item';
        m.parent=this;
        m.atualizaIcone();

        this.markers[id]=m;
        this.markerCoords.push(m.getLatLng());
        this.msAddPlacemark.push(m);
        if(this.msAddPlacemark.length>=10000000){
            var placemarks=this.msAddPlacemark;
            new Promise((resolve)=>{
                this.flushAddPlacemarkArray(placemarks);
                resolve();
            });
            this.msAddPlacemark=[];
        }
        return m;
    },

    flushAddPlacemarkArray: function (placemarks){
        if(placemarks.length>0){
            this.visibleLayer = new L.FeatureGroup(placemarks);
            this.fire('addlayer', {layer: this.visibleLayer});
            this.addLayer(this.visibleLayer);
        }
    },
    curMark:null,
    getNextMarker(a){
        if(this.curMark.next){
            this.curMark=this.curMark.next;
            return this.curMark;
        }else{
            return null;
        }
    },
    getPreviousMarker(a){
        if(this.curMark.previous){
            this.curMark=this.curMark.previous;
            return this.curMark;
        }else{
            return null;
        }
    },
    getLastMarker(a){
        this.curMark = this.orderedVisiblePlacemarks[this.orderedVisiblePlacemarks.length-1];
        return this.curMark;
    },
    getFirstMarker(a){
        this.curMark = this.placemarks[this.placemarkIndexes[0]];
        return this.curMark;
    },
    clearVisibleMarkers(){
        if(this.curMark){
            let mark=this.curMark;
            mark.hideDirectionLines();
            let i = this.selectedPlacemarks.indexOf(mark);
            if(i>-1){
                this.selectedPlacemarks.splice(i,1);
            }
            if(mark.track){
                if(this.hasLayer(mark.track)){
                    this.removeLayer(mark.track);
                }
            }
        }
        if(this.lastVisibleTrack){
            if(this.hasLayer(this.lastVisibleTrack)){
                this.removeLayer(this.lastVisibleTrack);
            }
        }
        this.orderedVisiblePlacemarks=[];
        this.visibleMarkerCoords=[];
        if(this.pathsVisible){
            this.removeLayer(this.paths);
        }
        this.pathsVisible=false;

        this.paths=null;

        this.fullyLoaded = new Promise((resolve, reject) => {this.resolveFullyLoaded = resolve});
        this.afterFullyLoadedEvent = this.fullyLoaded.then((track)=>{
            if(track.onFullyLoaded){
                track.onFullyLoaded();
            }
        });


        this.placemarks=[];
        this.placemarkIndexes=[];
        if(this.visibleLayer) this.removeLayer(this.visibleLayer);
        this.visibleLayer=null;
    },
    orderVisibleMarkers(){
            if(this.placemarks.length>0){
                if(this.visibleLayer) this.removeLayer(this.visibleLayer);
                this.visibleLayer = new L.FeatureGroup(this.placemarks);
                this.fire('addlayer', {layer: this.visibleLayer});
                this.addLayer(this.visibleLayer);
            }
            var that = this;
            if(that.placemarks.length>0){
                this.orderPromise = new Promise((resolve, reject) => {
                    try{
                        for(let i=0; i<this.placemarkIndexes.length; i++){
                            let j = that.placemarkIndexes[i];
                            that.orderedVisiblePlacemarks[j]=that.placemarks[i];
                            that.visibleMarkerCoords[j]=that.placemarks[i].getLatLng();
                        }
                        let m=null;
                        let lastPlacemark=null;
                        for(let i=0; i<that.orderedVisiblePlacemarks.length; i++){
                            m=that.orderedVisiblePlacemarks[i];
                            if(m){
                                if(m.nextLine && that.hasLayer(m.nextLine)){
                                    that.removeLayer(m.nextLine);
                                }
                                m.nextLine=null;
                                if(m.previousLine && that.hasLayer(m.previousLine)){
                                    that.removeLayer(m.previousLine);
                                }
                                m.previousLine=null;
                                if(lastPlacemark){
                                    lastPlacemark.next = m;
                                    m.previous = lastPlacemark;
                                }else{
                                    m.previous = null;
                                }
                                lastPlacemark=m;
                            }
                        }
                        if(m){
                            m.next=null;
                        }
                        resolve();
                    }catch(e){
                        alert(e);
                        reject();
                    }
                });
                let self = this;
                this.orderPromise.then(()=>{
                    if(self.resolveFullyLoaded){
                        self.resolveFullyLoaded(self);
                    }
                });
            }

        /*
        Promise.all(this.addpromises).then(()=>{
        });*/
    },
    drawPolyline(a){
        try{
            if(a){
                let m=this.markers['marker_'+a[0]];

                if(m.track){
                    poly=m.track;
                }else{
                    let latLngs = [];
                    for(let i=0; i<a.length; i++){
                        m=this.markers['marker_'+a[i]];
                        latLngs.push(m.getLatLng());
                    }
                    poly=L.polyline(latLngs, this.trackLineStyle);
                    for(let i=0; i<a.length; i++){
                        m=this.markers['marker_'+a[i]];
                        m.track=poly;
                    }
                }
                poly=poly.arrowheads({
                      size: '18px',
                      fill: true,
                      yawn: 25,
                      frequency: 'allvertices'
                });
                this.lastVisibleTrack=poly;
                this.addLayer(poly);
            }
        }catch(e){
            alert(e);
        }
    },
    showMarkers(a){
        try{
            if(a){
                for(let i=0; i<a.length; i++){
                    let m=this.markers['marker_'+a[i][0]];
                    if(m){
                        this.placemarks.push(m);
                        this.placemarkIndexes.push(a[i][1]);
                        if(a[i][2]){
                            if(m.checked != 'true'){
                                m.checked = 'true';
                                m.atualizaIcone();
                            }
                        }else{
                            if(m.checked != 'false'){
                                m.checked = 'false';
                                m.atualizaIcone();
                            }
                        }
                        this.orderedVisiblePlacemarks.push(null);
                        this.visibleMarkerCoords.push(null);
                    }
                }
            }
        }catch(e){
            alert(e);
        }
    },
    createMarkers(a){
        try{
            if(a){
                    for(let i=0; i<a.length; i++){
                        m = this.addPlacemark('marker_'+a[i][0], a[i][2], a[i][3], a[i][4], a[i][5], a[i][6], a[i][7], {});
                        this.markers.push(m);
                        this.placemarks.push(m);
                        this.placemarkIndexes.push(a[i][1]);
                        this.orderedVisiblePlacemarks.push(null);
                        this.visibleMarkerCoords.push(null);
                    }
                    /*
                this.addpromises.push(new Promise((resolve)=>{
                    resolve();
                }));*/
            }
        }catch(e){
            alert(e);
        }
    },
	parsePlacemark: function (place, xml, style, options) {
		var h, i, j, k, el, il, opts = options || {};

		el = place.getElementsByTagName('styleUrl');
		for (i = 0; i < el.length; i++) {
			var url = el[i].childNodes[0].nodeValue;
			for (var a in style[url]) {
				opts[a] = style[url][a];
			}
		}

		il = place.getElementsByTagName('Style')[0];
		if (il) {
			var inlineStyle = this.parseStyle(place);
			if (inlineStyle) {
				for (k in inlineStyle) {
					opts[k] = inlineStyle[k];
				}
			}
		}

		var multi = ['MultiGeometry', 'MultiTrack', 'gx:MultiTrack'];
		for (h in multi) {
			el = place.getElementsByTagName(multi[h]);
			for (i = 0; i < el.length; i++) {
				var layer = this.parsePlacemark(el[i], xml, style, opts);
				if (layer === undefined)
					continue;
				this.addPlacePopup(place, layer);
				return layer;
			}
		}

		var layers = [];

		var parse = ['LineString', 'Polygon', 'Point', 'Track', 'gx:Track'];
		for (j in parse) {
			var tag = parse[j];
			el = place.getElementsByTagName(tag);
			for (i = 0; i < el.length; i++) {
				var l = this['parse' + tag.replace(/gx:/, '')](el[i], xml, opts);
				if (l) {
					el2 = place.getElementsByTagName('ExtendedData');
					if(el2){
						el2 = el2[0].getElementsByTagName('Data');
						for (j = 0; j < el2.length; j++) {
							l[el2[j].getAttribute('name')]=el2[j].childNodes[0].childNodes[0].nodeValue;
						}
						this.markers[l.id]=l;
						l.atualizaIcone();
						layers.push(l);
					}
				}
			}
		}

		if (!layers.length) {
			return;
		}
		var layer = layers[0];
		if (layers.length > 1) {
			layer = new L.FeatureGroup(layers);
		}

		this.addPlacePopup(place, layer);
		return layer;
	},

      addPlacePopup: function(place, layer) {
        var el, i, j, name, descr = '';
        el = place.getElementsByTagName('name');
        if (el.length && el[0].childNodes.length) {
          name = el[0].childNodes[0].nodeValue;
    	  layer.name=name;
        }
        el = place.getElementsByTagName('description');
        for (i = 0; i < el.length; i++) {
          for (j = 0; j < el[i].childNodes.length; j++) {
            descr = descr + el[i].childNodes[j].nodeValue;
          }
        }
        layer.descr=descr;

        if (name) {
          layer.bindPopup('<input type="checkbox" id="marker_checkbox" value=""/><h2>' + name + '</h2>' + descr, { className: 'kml-popup'});
        }
      },

	parseCoords: function (xml) {
		var el = xml.getElementsByTagName('coordinates');
		return this._read_coords(el[0]);
	},

	parseLineString: function (line, xml, options) {
		var coords = this.parseCoords(line);
		if (!coords.length) { return; }
		return new L.Polyline(coords, options);
	},

	parseTrack: function (line, xml, options) {
		var el = xml.getElementsByTagName('gx:coord');
		if (el.length === 0) { el = xml.getElementsByTagName('coord'); }
		var coords = [];
		for (var j = 0; j < el.length; j++) {
			coords = coords.concat(this._read_gxcoords(el[j]));
		}
		if (!coords.length) { return; }
		return new L.Polyline(coords, options);
	},

	parsePoint: function (line, xml, options) {
		var el = line.getElementsByTagName('coordinates');
		if (!el.length) {
			return;
		}
		var ll = el[0].childNodes[0].nodeValue.split(',');
		var m = new L.KMLMarker(new L.LatLng(ll[1], ll[0]), options);
/*		m.bindPopup("<b>"
				+line.parentElement.getElementsByTagName('name')[0].nodeValue
				+"</b>"
				+line.parentElement.getElementsByTagName('id')[0].nodeValue
				);
*/		return m;
	},

	parsePolygon: function (line, xml, options) {
		var el, polys = [], inner = [], i, coords;
		el = line.getElementsByTagName('outerBoundaryIs');
		for (i = 0; i < el.length; i++) {
			coords = this.parseCoords(el[i]);
			if (coords) {
				polys.push(coords);
			}
		}
		el = line.getElementsByTagName('innerBoundaryIs');
		for (i = 0; i < el.length; i++) {
			coords = this.parseCoords(el[i]);
			if (coords) {
				inner.push(coords);
			}
		}
		if (!polys.length) {
			return;
		}
		if (options.fillColor) {
			options.fill = true;
		}
		if (polys.length === 1) {
			return new L.Polygon(polys.concat(inner), options);
		}
		return new L.MultiPolygon(polys, options);
	},

	getLatLngs: function (xml) {
		var el = xml.getElementsByTagName('coordinates');
		var coords = [];
		for (var j = 0; j < el.length; j++) {
			// text might span many childNodes
			coords = coords.concat(this._read_coords(el[j]));
		}
		return coords;
	},

	_read_coords: function (el) {
		var text = '', coords = [], i;
		for (i = 0; i < el.childNodes.length; i++) {
			text = text + el.childNodes[i].nodeValue;
		}
		text = text.split(/[\s\n]+/);
		for (i = 0; i < text.length; i++) {
			var ll = text[i].split(',');
			if (ll.length < 2) {
				continue;
			}
			coords.push(new L.LatLng(ll[1], ll[0]));
		}
		return coords;
	},

	_read_gxcoords: function (el) {
		var text = '', coords = [];
		text = el.firstChild.nodeValue.split(' ');
		coords.push(new L.LatLng(text[1], text[0]));
		return coords;
	},

	parseGroundOverlay: function (xml) {
		var latlonbox = xml.getElementsByTagName('LatLonBox')[0];
		var bounds = new L.LatLngBounds(
			[
				latlonbox.getElementsByTagName('south')[0].childNodes[0].nodeValue,
				latlonbox.getElementsByTagName('west')[0].childNodes[0].nodeValue
			],
			[
				latlonbox.getElementsByTagName('north')[0].childNodes[0].nodeValue,
				latlonbox.getElementsByTagName('east')[0].childNodes[0].nodeValue
			]
		);
		var attributes = {Icon: true, href: true, color: true};
		function _parse (xml) {
			var options = {}, ioptions = {};
			for (var i = 0; i < xml.childNodes.length; i++) {
				var e = xml.childNodes[i];
				var key = e.tagName;
				if (!attributes[key]) { continue; }
				var value = e.childNodes[0].nodeValue;
				if (key === 'Icon') {
					ioptions = _parse(e);
					if (ioptions.href) { options.href = ioptions.href; }
				} else if (key === 'href') {
					options.href = value;
				} else if (key === 'color') {
					options.opacity = parseInt(value.substring(0, 2), 16) / 255.0;
					options.color = '#' + value.substring(6, 8) + value.substring(4, 6) + value.substring(2, 4);
				}
			}
			return options;
		}
		var options = {};
		options = _parse(xml);
		if (latlonbox.getElementsByTagName('rotation')[0] !== undefined) {
			var rotation = latlonbox.getElementsByTagName('rotation')[0].childNodes[0].nodeValue;
			options.rotation = parseFloat(rotation);
		}
		return new L.RotatedImageOverlay(options.href, bounds, {opacity: options.opacity, angle: options.rotation});
	}

});

L.KMLIcon = L.Icon.extend({
	options: {
		iconSize: [32, 32],
		iconAnchor: [16, 16],
	},
	_setIconStyles: function (img, name) {
		L.Icon.prototype._setIconStyles.apply(this, [img, name]);
	},
	_createImg: function (src, el) {
		el = el || document.createElement('img');
		el.onload = this.applyCustomStyles.bind(this,el)
		el.src = src;
		return el;
	},
	applyCustomStyles: function(img) {
		var options = this.options;
		var width = options.iconSize[0];
		var height = options.iconSize[1];

		this.options.popupAnchor = [0,(-0.83*height)];
		if (options.anchorType.x === 'fraction')
			img.style.marginLeft = (-options.anchorRef.x * width) + 'px';
		if (options.anchorType.y === 'fraction')
			img.style.marginTop  = ((-(1 - options.anchorRef.y) * height) + 1) + 'px';
		if (options.anchorType.x === 'pixels')
			img.style.marginLeft = (-options.anchorRef.x) + 'px';
		if (options.anchorType.y === 'pixels')
			img.style.marginTop  = (options.anchorRef.y - height + 1) + 'px';
	}
});


L.checkMarker = function(id){
		var marker=null;
       	for (var ind in track.markers){
			if(ind==id)
				marker=track.markers[ind];
		}

		if(marker.checked=='true'){
			marker.checked='false';
		}else{
			marker.checked='true';
		}
		marker.atualizaIcone();
		window.app.checkMarkerBF(marker.id, marker.checked=='true');
};

L.KMLMarker = L.Marker.extend({
	options: {
		icon: new L.KMLIcon.Default()
	},
	lastClickTimestamp : 0,
	CLICK_TOLERANCE : 200,
	onAdd: function (map) {
		L.Marker.prototype.onAdd.call(this, map);
		this.on('click', this.onClick);
	},
	onRemove: function (map) {
		this.off('click', this.onClick);
		L.Marker.prototype.onRemove.call(this, map);
	},
	atualizaIcone: function(){
		if(this.selected=='true'){
			if(this.checked=='true'){
				this.setIcon(this.styles['#itemSelecionadoMarcado'].icon);
			}else{
				this.setIcon(this.styles['#itemSelecionado'].icon);
			}
		}else{
			if(this.checked=='true'){
				this.setIcon(this.styles['#itemMarcado'].icon);
			}else{
				this.setIcon(this.styles['#item'].icon);
			}
		}
	},
    next:null,
    previous:null,
    nextLine:null,
    previousLine:null,
    directionLinesVisible:false,
    createNextDirectionLine: function(){
        if(this.nextLine){
        }else{
            if(this.next){
                let lagLng = null;
                let nextLagLng = null;
                if(this._spiderLeg){
                    latLng = this._spiderLeg.getLatLngs()[0];
                }else{
                    latLng = this.getLatLng();
                }
                if(this.next._spiderLeg){
                    nextLatLng = this.next._spiderLeg.getLatLngs()[0];
                }else{
                    nextLatLng = this.next.getLatLng();
                }
                this.nextLine = L.polyline([latLng, nextLatLng], this.parent.nextlinestyle);
                this.nextLine.arrowheads({
                      size: "18px",
                      fill: true,
                      yawn: 30,
                      frequency: 'endonly'
                    });
            }
        }
    },
    createDirectionLines: function(){
        this.createNextDirectionLine();
        if(this.previousLine){
        }else{
            if(this.previous){
                this.previous.createNextDirectionLine();
                this.previousLine = this.previous.nextLine;
            }
        }
    },

    hideTrack(){
        if(this.track){
            this.parent.removeLayer(this.track);
        }
    },

    showDirectionLines: function(){
        this.createDirectionLines();
        if(this.nextLine){
            this.nextLine.setStyle(this.parent.nextlinestyle);
            this.parent.addLayer(this.nextLine);
        }
        if(this.previousLine) {
            this.previousLine.setStyle(this.parent.previouslinestyle);
            this.parent.addLayer(this.previousLine);
        }
        this.directionLinesVisible=true;
    },

    hideDirectionLines: function(){
        this.createDirectionLines();
        if(this.nextLine) this.parent.removeLayer(this.nextLine);
        if(this.previousLine) this.parent.removeLayer(this.previousLine);
        this.directionLinesVisible=false;
    },
	onClick: function(e){
        try{
            window.clickedMark = this;
            var modf = '';

            //workaround to skip leaflet behaviour that invokes onClick twice, the one programatically invoked is skipped;
            if(!e.originalEvent.isTrusted) {
                return;
            }

            if(this.parent){
                if(!e.originalEvent.ctrlKey && !e.originalEvent.shiftKey){
                    this.parent.deselectAll();
                }
            }

            if(e.originalEvent.ctrlKey){
                modf=modf+'|ctrl';
                if(this.checked=='true'){
                    this.checked='false';
                }else{
                    this.checked='true';
                }
            }else{
                if(this.selected=='true'){
                    this.parent.unhighlight(this);
                }else{
                    this.parent.highlight(this);
                }
            }
            this.atualizaIcone();

            if(this.checked && this.checked=='true'){
                document.getElementById('marker_checkbox_'+this.id).checked=true;
            }else{
                document.getElementById('marker_checkbox_'+this.id).checked=false;
            }

            var button = (typeof e.originalEvent.which != "undefined") ? e.originalEvent.which : e.originalEvent.button;

            if(e.originalEvent.shiftKey){
                modf=modf+'|shift';

                window.app.markerMouseClickedBF(this.id, button, modf);
                if(e.originalEvent.ctrlKey){
                    window.app.checkMarkerBF(this.id, this.checked=='true');
                }
            }else{
                if(e.originalEvent.ctrlKey){
                    window.app.checkMarkerBF(this.id, this.checked=='true');
                }
                window.app.markerMouseClickedBF(this.id, button, modf);
            }

            this.parent.curMark=this;

            var that = this;
        }catch(e){
            alert(e);
        }
	},
	selected:false,
	checked:false
});

// Inspired by https://github.com/bbecquet/Leaflet.PolylineDecorator/tree/master/src
L.RotatedImageOverlay = L.ImageOverlay.extend({
	options: {
		angle: 0
	},
	_reset: function () {
		L.ImageOverlay.prototype._reset.call(this);
		this._rotate();
	},
	_animateZoom: function (e) {
		L.ImageOverlay.prototype._animateZoom.call(this, e);
		this._rotate();
	},
	_rotate: function () {
        if (L.DomUtil.TRANSFORM) {
            // use the CSS transform rule if available
            this._image.style[L.DomUtil.TRANSFORM] += ' rotate(' + this.options.angle + 'deg)';
        } else if (L.Browser.ie) {
            // fallback for IE6, IE7, IE8
            var rad = this.options.angle * (Math.PI / 180),
                costheta = Math.cos(rad),
                sintheta = Math.sin(rad);
            this._image.style.filter += ' progid:DXImageTransform.Microsoft.Matrix(sizingMethod=\'auto expand\', M11=' +
                costheta + ', M12=' + (-sintheta) + ', M21=' + sintheta + ', M22=' + costheta + ')';
        }
	},
	getBounds: function () {
		return this._bounds;
	}
});
