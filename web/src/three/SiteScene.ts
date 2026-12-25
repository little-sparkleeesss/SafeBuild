import * as THREE from 'three'
import { OrbitControls } from 'three/examples/jsm/controls/OrbitControls.js'
import { CSS2DObject, CSS2DRenderer } from 'three/examples/jsm/renderers/CSS2DRenderer.js'
import type { ActuatorState, DeviceStatus, DeviceType } from '@/api/types'

export interface ScenePointData {
  id: string
  name: string
  description?: string | null
  x: number
  y: number
  z: number
}

export interface SceneDeviceData {
  id: string
  name: string
  type: DeviceType
  pointId: string
  enabled: boolean
  status: DeviceStatus
  actuatorState?: ActuatorState | null
}

export interface SiteSceneOptions {
  onSelect?: (pointId: string | null, deviceId: string | null) => void
}

const STATUS_COLORS: Record<DeviceStatus, string> = {
  ONLINE: '#2fe0ae',
  OFFLINE: '#ff6b60',
  DISABLED: '#6d8197',
}

const STATUS_LABELS: Record<DeviceStatus, string> = {
  ONLINE: '在线',
  OFFLINE: '离线',
  DISABLED: '已停用',
}

const TYPE_SHORT: Record<DeviceType, string> = {
  ENV_SENSOR: '环境',
  SPRINKLER: '喷淋',
  CAMERA: '摄像',
}

const TYPE_LABELS: Record<DeviceType, string> = {
  ENV_SENSOR: '环境传感器',
  SPRINKLER: '喷淋器',
  CAMERA: '摄像头',
}

const SPRAY_COLOR = '#52dcff'
const ALARM_COLOR = '#ffb020'
const SELECT_COLOR = '#ffd166'

interface PointVisual {
  point: ScenePointData
  baseY: number
  padMat: THREE.MeshStandardMaterial
  padRingMat: THREE.MeshBasicMaterial
  alarmRingA: THREE.Mesh<THREE.RingGeometry, THREE.MeshBasicMaterial>
  alarmRingB: THREE.Mesh<THREE.RingGeometry, THREE.MeshBasicMaterial>
  selectedHalo: THREE.Mesh<THREE.RingGeometry, THREE.MeshBasicMaterial>
  labelEl: HTMLDivElement
  nameEl: HTMLSpanElement
  alertEl: HTMLSpanElement
  alarmCount: number
  selected: boolean
}

interface DeviceVisual {
  device: SceneDeviceData
  bodyMat: THREE.MeshStandardMaterial
  lensMat: THREE.MeshStandardMaterial | null
  groundRingMat: THREE.MeshBasicMaterial
  beamMat: THREE.LineBasicMaterial
  spray: THREE.Points<THREE.BufferGeometry, THREE.PointsMaterial>
  sprayCone: THREE.Mesh<THREE.CylinderGeometry, THREE.MeshBasicMaterial>
  sprayHalo: THREE.Mesh<THREE.RingGeometry, THREE.MeshBasicMaterial>
  sprayPositions: Float32Array
  sprayPhases: Float32Array
  sprayAngles: Float32Array
  sprayRadials: Float32Array
  spraySpins: Float32Array
  labelEl: HTMLDivElement
  badgeEl: HTMLSpanElement
  nameEl: HTMLSpanElement
  stateEl: HTMLSpanElement
  selected: boolean
  spraying: boolean
}

function disposeRoot(root: THREE.Object3D): void {
  const geometries = new Set<THREE.BufferGeometry>()
  const materials = new Set<THREE.Material>()

  root.traverse((obj) => {
    if (obj instanceof CSS2DObject) {
      const element = obj.element as HTMLElement | undefined
      element?.remove()
    }
    const mesh = obj as THREE.Mesh
    if (mesh.geometry) geometries.add(mesh.geometry)
    const material = mesh.material
    if (Array.isArray(material)) {
      for (const item of material) materials.add(item)
    } else if (material) {
      materials.add(material)
    }
    const line = obj as THREE.Line
    if (line.geometry) geometries.add(line.geometry)
    if (line.material) {
      if (Array.isArray(line.material)) {
        for (const item of line.material) materials.add(item)
      } else {
        materials.add(line.material)
      }
    }
  })

  for (const geometry of geometries) geometry.dispose()
  for (const material of materials) material.dispose()
}

function buildStructureKey(points: ScenePointData[], devices: SceneDeviceData[]): string {
  const p = points
    .map((item) => `${item.id}:${item.name}:${item.x},${item.y},${item.z}`)
    .sort()
    .join('|')
  const d = devices
    .map((item) => `${item.id}:${item.name}:${item.type}:${item.pointId}`)
    .sort()
    .join('|')
  return `${p}||${d}`
}

function buildCoordKey(points: ScenePointData[]): string {
  return points
    .map((item) => `${item.id}:${item.x},${item.y},${item.z}`)
    .sort()
    .join('|')
}

export class SiteScene {
  private readonly container: HTMLElement
  private readonly options: SiteSceneOptions
  private readonly renderer: THREE.WebGLRenderer
  private readonly labelRenderer: CSS2DRenderer
  private readonly scene: THREE.Scene
  private readonly camera: THREE.PerspectiveCamera
  private readonly controls: OrbitControls
  private readonly raycaster = new THREE.Raycaster()
  private readonly pointer = new THREE.Vector2()
  private readonly markersRoot = new THREE.Group()
  private readonly clickable: THREE.Mesh[] = []
  private readonly pointVisuals = new Map<string, PointVisual>()
  private readonly deviceVisuals = new Map<string, DeviceVisual>()
  private readonly resizeObserver: ResizeObserver

  private envGroup: THREE.Group | null = null
  private orderedPoints: ScenePointData[] = []
  private orderedDevices: SceneDeviceData[] = []
  private points = new Map<string, ScenePointData>()
  private devices = new Map<string, SceneDeviceData>()
  private alarmCounts: Record<string, number> = {}
  private selectedPointId: string | null = null
  private selectedDeviceId: string | null = null
  private structureKey = ''
  private coordKey = ''
  private pointerDown: { x: number; y: number } | null = null
  private raf = 0
  private readonly startTime = performance.now()
  private readonly reducedMotion: boolean
  private disposed = false

  constructor(container: HTMLElement, options: SiteSceneOptions = {}) {
    this.container = container
    this.options = options
    this.reducedMotion =
      typeof window !== 'undefined' &&
      typeof window.matchMedia === 'function' &&
      window.matchMedia('(prefers-reduced-motion: reduce)').matches

    this.scene = new THREE.Scene()
    this.scene.background = new THREE.Color(0x07101d)

    this.camera = new THREE.PerspectiveCamera(42, 1, 0.1, 1000)
    this.camera.position.set(18, 17, 21)

    this.renderer = new THREE.WebGLRenderer({
      antialias: true,
      alpha: false,
      powerPreference: 'high-performance',
    })
    this.renderer.setPixelRatio(Math.min(window.devicePixelRatio || 1, 2))
    this.renderer.outputColorSpace = THREE.SRGBColorSpace
    this.renderer.toneMapping = THREE.ACESFilmicToneMapping
    this.renderer.toneMappingExposure = 1.12

    const canvas = this.renderer.domElement
    canvas.style.position = 'absolute'
    canvas.style.inset = '0'
    canvas.style.width = '100%'
    canvas.style.height = '100%'
    canvas.style.display = 'block'
    canvas.style.zIndex = '0'
    canvas.style.cursor = 'grab'
    canvas.style.touchAction = 'none'
    this.container.appendChild(canvas)

    this.labelRenderer = new CSS2DRenderer()
    const labelDom = this.labelRenderer.domElement
    labelDom.style.position = 'absolute'
    labelDom.style.inset = '0'
    labelDom.style.width = '100%'
    labelDom.style.height = '100%'
    labelDom.style.pointerEvents = 'none'
    labelDom.style.zIndex = '2'
    this.container.appendChild(labelDom)

    this.controls = new OrbitControls(this.camera, canvas)
    this.controls.enableDamping = true
    this.controls.dampingFactor = 0.08
    this.controls.rotateSpeed = 0.65
    this.controls.zoomSpeed = 0.85
    this.controls.panSpeed = 0.75
    this.controls.minPolarAngle = 0.12
    this.controls.maxPolarAngle = Math.PI * 0.485
    this.controls.minDistance = 6
    this.controls.maxDistance = 360
    this.controls.target.set(0, 1, 0)
    this.controls.update()

    this.addLights()
    this.scene.add(this.markersRoot)

    canvas.addEventListener('pointerdown', this.handlePointerDown)
    canvas.addEventListener('pointerup', this.handlePointerUp)
    canvas.addEventListener('pointermove', this.handlePointerMove)
    canvas.addEventListener('pointerleave', this.handlePointerLeave)

    this.resizeObserver = new ResizeObserver(() => this.resize())
    this.resizeObserver.observe(this.container)
    this.resize()

    this.raf = requestAnimationFrame(this.tick)
  }

  private addLights(): void {
    const hemi = new THREE.HemisphereLight(0xa9d4ff, 0x081521, 1.25)
    this.scene.add(hemi)

    const key = new THREE.DirectionalLight(0xfff3dd, 2.35)
    key.position.set(22, 36, 18)
    this.scene.add(key)

    const rim = new THREE.DirectionalLight(0x56e0cf, 1.0)
    rim.position.set(-20, 18, -16)
    this.scene.add(rim)

    const ambient = new THREE.AmbientLight(0x8fb4dc, 0.32)
    this.scene.add(ambient)
  }

  private resize(): void {
    if (this.disposed) return
    const width = this.container.clientWidth
    const height = this.container.clientHeight
    if (width === 0 || height === 0) return
    this.renderer.setSize(width, height)
    this.labelRenderer.setSize(width, height)
    this.camera.aspect = width / height
    this.camera.updateProjectionMatrix()
  }

  /* ---------- Public API ---------- */
  setData(
    points: ScenePointData[],
    devices: SceneDeviceData[],
    alarmCounts: Record<string, number>,
  ): void {
    if (this.disposed) return

    this.alarmCounts = alarmCounts ?? {}
    this.orderedPoints = points
    this.orderedDevices = devices
    this.points = new Map(points.map((item) => [item.id, item]))
    this.devices = new Map(devices.map((item) => [item.id, item]))

    if (this.selectedPointId && !this.points.has(this.selectedPointId)) {
      this.selectedPointId = null
      this.selectedDeviceId = null
      this.options.onSelect?.(null, null)
    }
    if (this.selectedDeviceId && !this.devices.has(this.selectedDeviceId)) {
      this.selectedDeviceId = null
    }

    const nextStructure = buildStructureKey(points, devices)
    const nextCoord = buildCoordKey(points)
    const structureChanged = nextStructure !== this.structureKey
    const coordChanged = nextCoord !== this.coordKey || !this.envGroup

    this.structureKey = nextStructure
    this.coordKey = nextCoord

    if (structureChanged) {
      this.rebuildMarkers()
    }
    if (coordChanged) {
      this.buildEnvironment(points)
      this.fitCameraForPoints(points)
    }
    this.refreshStates()
  }

  setSelection(pointId: string | null, deviceId: string | null): void {
    if (this.disposed) return
    const validPoint = pointId && this.points.has(pointId) ? pointId : null
    const validDevice =
      validPoint && deviceId && this.devices.has(deviceId) ? deviceId : null
    this.selectedPointId = validPoint
    this.selectedDeviceId = validDevice
    this.refreshStates()
  }

  resetView(): void {
    if (this.disposed) return
    this.fitCameraForPoints(this.orderedPoints)
  }

  dispose(): void {
    if (this.disposed) return
    this.disposed = true
    cancelAnimationFrame(this.raf)
    this.resizeObserver.disconnect()

    const canvas = this.renderer.domElement
    canvas.removeEventListener('pointerdown', this.handlePointerDown)
    canvas.removeEventListener('pointerup', this.handlePointerUp)
    canvas.removeEventListener('pointermove', this.handlePointerMove)
    canvas.removeEventListener('pointerleave', this.handlePointerLeave)

    this.controls.dispose()
    this.clearMarkers()
    this.scene.remove(this.markersRoot)
    if (this.envGroup) {
      this.scene.remove(this.envGroup)
      disposeRoot(this.envGroup)
      this.envGroup = null
    }
    this.labelRenderer.domElement.remove()
    this.renderer.dispose()
    try {
      this.renderer.forceContextLoss()
    } catch {
      // ignore
    }
    canvas.remove()
  }

  /* ---------- Environment & camera ---------- */
  private computeBounds(points: ScenePointData[]): {
    centerX: number
    centerZ: number
    maxSpan: number
  } {
    if (points.length === 0) {
      return { centerX: 0, centerZ: 0, maxSpan: 24 }
    }
    let minX = Infinity
    let maxX = -Infinity
    let minZ = Infinity
    let maxZ = -Infinity
    for (const point of points) {
      minX = Math.min(minX, point.x)
      maxX = Math.max(maxX, point.x)
      minZ = Math.min(minZ, point.z)
      maxZ = Math.max(maxZ, point.z)
    }
    return {
      centerX: (minX + maxX) / 2,
      centerZ: (minZ + maxZ) / 2,
      maxSpan: Math.max(maxX - minX, maxZ - minZ, 18),
    }
  }

  private buildEnvironment(points: ScenePointData[]): void {
    if (this.envGroup) {
      this.scene.remove(this.envGroup)
      disposeRoot(this.envGroup)
      this.envGroup = null
    }

    const { centerX, centerZ, maxSpan } = this.computeBounds(points)
    const pad = Math.max(8, maxSpan * 0.3)
    const gridSize = Math.max(36, Math.ceil((maxSpan + pad * 2) / 8) * 8)
    const divisions = Math.max(12, Math.min(64, Math.round(gridSize / 2.5)))

    const group = new THREE.Group()

    const groundGeo = new THREE.PlaneGeometry(gridSize * 2.4, gridSize * 2.4)
    const groundMat = new THREE.MeshStandardMaterial({
      color: 0x0a1a2b,
      roughness: 0.94,
      metalness: 0.08,
      emissive: 0x050d16,
      emissiveIntensity: 0.85,
    })
    const ground = new THREE.Mesh(groundGeo, groundMat)
    ground.rotation.x = -Math.PI / 2
    ground.position.set(centerX, -0.02, centerZ)
    group.add(ground)

    const grid = new THREE.GridHelper(gridSize, divisions, 0x2d5d7e, 0x173b56)
    grid.position.set(centerX, 0.012, centerZ)
    const gridMaterial = grid.material as THREE.Material | THREE.Material[]
    if (Array.isArray(gridMaterial)) {
      for (const material of gridMaterial) {
        material.transparent = true
        material.opacity = 0.62
        material.depthWrite = false
      }
    } else {
      gridMaterial.transparent = true
      gridMaterial.opacity = 0.62
      gridMaterial.depthWrite = false
    }
    group.add(grid)

    const half = gridSize / 2
    const borderPoints = [
      new THREE.Vector3(centerX - half, 0.025, centerZ - half),
      new THREE.Vector3(centerX + half, 0.025, centerZ - half),
      new THREE.Vector3(centerX + half, 0.025, centerZ + half),
      new THREE.Vector3(centerX - half, 0.025, centerZ + half),
    ]
    const borderGeo = new THREE.BufferGeometry().setFromPoints(borderPoints)
    const borderMat = new THREE.LineBasicMaterial({
      color: 0x3c7699,
      transparent: true,
      opacity: 0.65,
    })
    const border = new THREE.LineLoop(borderGeo, borderMat)
    group.add(border)

    this.envGroup = group
    this.scene.add(group)
  }

  private fitCameraForPoints(points: ScenePointData[]): void {
    const { centerX, centerZ, maxSpan } = this.computeBounds(points)
    const averageY =
      points.length > 0 ? points.reduce((sum, item) => sum + item.y, 0) / points.length : 0
    const target = new THREE.Vector3(
      centerX,
      1.1 + Math.min(4, Math.max(0, averageY * 0.35)),
      centerZ,
    )
    const distance = Math.max(24, maxSpan * 1.5 + 14)
    const direction = new THREE.Vector3(1.0, 0.82, 1.15).normalize()

    this.camera.position.copy(target).addScaledVector(direction, distance)
    this.camera.near = Math.max(0.1, distance / 600)
    this.camera.far = Math.max(900, distance * 14)
    this.camera.updateProjectionMatrix()

    this.controls.target.copy(target)
    this.controls.minDistance = Math.max(5, distance * 0.18)
    this.controls.maxDistance = Math.max(160, distance * 4.5)
    this.controls.update()
  }

  /* ---------- Markers ---------- */
  private clearMarkers(): void {
    for (const visual of this.pointVisuals.values()) visual.labelEl.remove()
    for (const visual of this.deviceVisuals.values()) visual.labelEl.remove()
    this.pointVisuals.clear()
    this.deviceVisuals.clear()
    this.clickable.length = 0
    disposeRoot(this.markersRoot)
    while (this.markersRoot.children.length > 0) {
      const child = this.markersRoot.children[0]
      if (!child) break
      this.markersRoot.remove(child)
    }
  }

  private rebuildMarkers(): void {
    this.clearMarkers()

    const devicesByPoint = new Map<string, SceneDeviceData[]>()
    for (const device of this.orderedDevices) {
      if (!this.points.has(device.pointId)) continue
      const list = devicesByPoint.get(device.pointId)
      if (list) list.push(device)
      else devicesByPoint.set(device.pointId, [device])
    }

    for (const point of this.orderedPoints) {
      const pointDevices = devicesByPoint.get(point.id) ?? []
      this.createPointVisual(point, pointDevices)
    }
  }

  private createPointVisual(point: ScenePointData, pointDevices: SceneDeviceData[]): void {
    const baseY = Math.max(1.1, point.y + 1.25)
    const group = new THREE.Group()
    group.position.set(point.x, 0, point.z)

    const padMat = new THREE.MeshStandardMaterial({
      color: 0x14324d,
      emissive: 0x0f3f52,
      emissiveIntensity: 0.35,
      roughness: 0.5,
      metalness: 0.35,
    })
    const pad = new THREE.Mesh(new THREE.CylinderGeometry(1.28, 1.42, 0.1, 40), padMat)
    pad.position.y = 0.05
    group.add(pad)

    const padRingMat = new THREE.MeshBasicMaterial({
      color: 0x2dd4bf,
      transparent: true,
      opacity: 0.6,
      side: THREE.DoubleSide,
      depthWrite: false,
    })
    const padRing = new THREE.Mesh(new THREE.RingGeometry(1.38, 1.52, 48), padRingMat)
    padRing.rotation.x = -Math.PI / 2
    padRing.position.y = 0.115
    group.add(padRing)

    const stemMat = new THREE.MeshBasicMaterial({
      color: 0x3e7899,
      transparent: true,
      opacity: 0.3,
    })
    const stem = new THREE.Mesh(new THREE.CylinderGeometry(0.032, 0.055, baseY, 8), stemMat)
    stem.position.y = baseY / 2
    group.add(stem)

    const hitMat = new THREE.MeshBasicMaterial({
      transparent: true,
      opacity: 0,
      depthWrite: false,
      colorWrite: false,
    })
    const hit = new THREE.Mesh(new THREE.CylinderGeometry(2.15, 2.15, 0.36, 16), hitMat)
    hit.position.y = 0.18
    hit.userData = { pointId: point.id, deviceId: null }
    group.add(hit)
    this.clickable.push(hit)

    const alarmRingA = new THREE.Mesh(
      new THREE.RingGeometry(1.95, 2.08, 56),
      new THREE.MeshBasicMaterial({
        color: ALARM_COLOR,
        transparent: true,
        opacity: 0.75,
        side: THREE.DoubleSide,
        depthWrite: false,
      }),
    )
    alarmRingA.rotation.x = -Math.PI / 2
    alarmRingA.position.y = 0.13
    alarmRingA.visible = false
    group.add(alarmRingA)

    const alarmRingB = new THREE.Mesh(
      new THREE.RingGeometry(1.95, 2.08, 56),
      new THREE.MeshBasicMaterial({
        color: ALARM_COLOR,
        transparent: true,
        opacity: 0.75,
        side: THREE.DoubleSide,
        depthWrite: false,
      }),
    )
    alarmRingB.rotation.x = -Math.PI / 2
    alarmRingB.position.y = 0.125
    alarmRingB.visible = false
    group.add(alarmRingB)

    const selectedHalo = new THREE.Mesh(
      new THREE.RingGeometry(1.62, 1.74, 56),
      new THREE.MeshBasicMaterial({
        color: SELECT_COLOR,
        transparent: true,
        opacity: 0.9,
        side: THREE.DoubleSide,
        depthWrite: false,
      }),
    )
    selectedHalo.rotation.x = -Math.PI / 2
    selectedHalo.position.y = 0.135
    selectedHalo.visible = false
    group.add(selectedHalo)

    const labelEl = document.createElement('div')
    labelEl.className = 'site-label site-point-label is-actionable'
    const dot = document.createElement('span')
    dot.className = 'site-point-dot'
    const nameEl = document.createElement('span')
    nameEl.className = 'site-point-name'
    nameEl.textContent = point.name
    const alertEl = document.createElement('span')
    alertEl.className = 'site-point-alert'
    alertEl.hidden = true
    labelEl.append(dot, nameEl, alertEl)
    labelEl.setAttribute('role', 'button')
    labelEl.tabIndex = 0
    labelEl.addEventListener('click', (event) => {
      event.stopPropagation()
      this.handleSelect(point.id, null)
    })
    labelEl.addEventListener('keydown', (event) => {
      if (event.key === 'Enter' || event.key === ' ') {
        event.preventDefault()
        event.stopPropagation()
        this.handleSelect(point.id, null)
      }
    })
    const labelObj = new CSS2DObject(labelEl)
    labelObj.position.set(0, baseY + 1.72, 0)
    group.add(labelObj)

    this.markersRoot.add(group)

    const visual: PointVisual = {
      point,
      baseY,
      padMat,
      padRingMat,
      alarmRingA,
      alarmRingB,
      selectedHalo,
      labelEl,
      nameEl,
      alertEl,
      alarmCount: 0,
      selected: false,
    }
    this.pointVisuals.set(point.id, visual)

    pointDevices.forEach((device, index) => {
      this.createDeviceVisual(group, point, baseY, device, index, pointDevices.length)
    })
  }

  private createDeviceVisual(
    pointGroup: THREE.Group,
    point: ScenePointData,
    baseY: number,
    device: SceneDeviceData,
    index: number,
    count: number,
  ): void {
    const radius = count === 1 ? 1.4 : count === 2 ? 1.65 : 1.85
    const angle =
      count === 1 ? Math.PI * 0.25 : (index / count) * Math.PI * 2 + Math.PI / 6
    const offsetX = Math.cos(angle) * radius
    const offsetZ = Math.sin(angle) * radius

    const group = new THREE.Group()
    group.position.set(offsetX, baseY, offsetZ)

    const statusColor = STATUS_COLORS[device.status]
    const bodyMat = new THREE.MeshStandardMaterial({
      color: statusColor,
      emissive: statusColor,
      emissiveIntensity: 0.45,
      roughness: 0.32,
      metalness: 0.38,
    })
    let lensMat: THREE.MeshStandardMaterial | null = null

    const shape = new THREE.Group()

    if (device.type === 'ENV_SENSOR') {
      const crystal = new THREE.Mesh(new THREE.OctahedronGeometry(0.42, 0), bodyMat)
      crystal.scale.set(1, 1.22, 1)
      shape.add(crystal)

      const orbitRing = new THREE.Mesh(new THREE.TorusGeometry(0.52, 0.026, 8, 36), bodyMat)
      orbitRing.rotation.x = Math.PI / 2.2
      orbitRing.rotation.z = 0.4
      shape.add(orbitRing)
    } else if (device.type === 'SPRINKLER') {
      const body = new THREE.Mesh(new THREE.CylinderGeometry(0.25, 0.34, 0.46, 10), bodyMat)
      body.position.y = -0.08
      shape.add(body)

      const nozzle = new THREE.Mesh(new THREE.ConeGeometry(0.22, 0.32, 10), bodyMat)
      nozzle.position.y = 0.31
      shape.add(nozzle)

      const collar = new THREE.Mesh(new THREE.TorusGeometry(0.29, 0.035, 8, 24), bodyMat)
      collar.rotation.x = Math.PI / 2
      collar.position.y = 0.08
      shape.add(collar)
    } else {
      const body = new THREE.Mesh(new THREE.BoxGeometry(0.58, 0.3, 0.36), bodyMat)
      body.position.y = 0.02
      shape.add(body)

      const hood = new THREE.Mesh(new THREE.BoxGeometry(0.66, 0.06, 0.42), bodyMat)
      hood.position.set(0, 0.2, 0.03)
      shape.add(hood)

      lensMat = new THREE.MeshStandardMaterial({
        color: 0x081624,
        emissive: 0x46c4ff,
        emissiveIntensity: 0.5,
        roughness: 0.22,
        metalness: 0.65,
      })
      const lens = new THREE.Mesh(new THREE.CylinderGeometry(0.13, 0.16, 0.16, 16), lensMat)
      lens.rotation.x = Math.PI / 2
      lens.position.set(0, 0.02, 0.25)
      shape.add(lens)

      const mount = new THREE.Mesh(new THREE.CylinderGeometry(0.06, 0.085, 0.3, 8), bodyMat)
      mount.position.set(0, -0.24, 0)
      shape.add(mount)

      shape.rotation.y = Math.PI / 2 - angle
    }

    group.add(shape)

    const groundRingMat = new THREE.MeshBasicMaterial({
      color: statusColor,
      transparent: true,
      opacity: 0.72,
      side: THREE.DoubleSide,
      depthWrite: false,
    })
    const groundRing = new THREE.Mesh(new THREE.RingGeometry(0.42, 0.55, 28), groundRingMat)
    groundRing.rotation.x = -Math.PI / 2
    groundRing.position.set(offsetX, 0.125, offsetZ)
    pointGroup.add(groundRing)

    const beamGeo = new THREE.BufferGeometry().setFromPoints([
      new THREE.Vector3(offsetX, 0.14, offsetZ),
      new THREE.Vector3(offsetX, Math.max(0.3, baseY - 0.4), offsetZ),
    ])
    const beamMat = new THREE.LineBasicMaterial({
      color: statusColor,
      transparent: true,
      opacity: 0.3,
    })
    const beam = new THREE.Line(beamGeo, beamMat)
    pointGroup.add(beam)

    const particleCount = 44
    const sprayPositions = new Float32Array(particleCount * 3)
    const sprayPhases = new Float32Array(particleCount)
    const sprayAngles = new Float32Array(particleCount)
    const sprayRadials = new Float32Array(particleCount)
    const spraySpins = new Float32Array(particleCount)
    for (let i = 0; i < particleCount; i += 1) {
      sprayPhases[i] = Math.random()
      sprayAngles[i] = Math.random() * Math.PI * 2
      sprayRadials[i] = 0.35 + Math.random() * 0.55
      spraySpins[i] = (Math.random() - 0.5) * 1.8
      sprayPositions[i * 3] = 0
      sprayPositions[i * 3 + 1] = 0
      sprayPositions[i * 3 + 2] = 0
    }
    const sprayGeo = new THREE.BufferGeometry()
    sprayGeo.setAttribute('position', new THREE.BufferAttribute(sprayPositions, 3))
    const sprayMat = new THREE.PointsMaterial({
      color: 0x72e4ff,
      size: 0.13,
      transparent: true,
      opacity: 0.92,
      depthWrite: false,
      blending: THREE.AdditiveBlending,
      sizeAttenuation: true,
    })
    const spray = new THREE.Points(sprayGeo, sprayMat)
    spray.position.y = 0.44
    spray.visible = false
    spray.frustumCulled = false
    group.add(spray)

    const sprayConeMat = new THREE.MeshBasicMaterial({
      color: SPRAY_COLOR,
      transparent: true,
      opacity: 0.1,
      depthWrite: false,
      side: THREE.DoubleSide,
      blending: THREE.AdditiveBlending,
    })
    const sprayCone = new THREE.Mesh(
      new THREE.CylinderGeometry(0.6, 0.05, 0.9, 20, 1, true),
      sprayConeMat,
    )
    sprayCone.position.y = 0.88
    sprayCone.visible = false
    group.add(sprayCone)

    const sprayHalo = new THREE.Mesh(
      new THREE.RingGeometry(0.58, 0.82, 32),
      new THREE.MeshBasicMaterial({
        color: SPRAY_COLOR,
        transparent: true,
        opacity: 0.6,
        side: THREE.DoubleSide,
        depthWrite: false,
      }),
    )
    sprayHalo.rotation.x = -Math.PI / 2
    sprayHalo.position.set(offsetX, 0.13, offsetZ)
    sprayHalo.visible = false
    pointGroup.add(sprayHalo)

    const deviceHit = new THREE.Mesh(
      new THREE.SphereGeometry(0.84, 12, 10),
      new THREE.MeshBasicMaterial({
        transparent: true,
        opacity: 0,
        depthWrite: false,
        colorWrite: false,
      }),
    )
    deviceHit.userData = { pointId: point.id, deviceId: device.id }
    group.add(deviceHit)
    this.clickable.push(deviceHit)

    const labelEl = document.createElement('div')
    labelEl.className = 'site-label site-device-label is-actionable'
    const badgeEl = document.createElement('span')
    badgeEl.className = 'site-dev-badge'
    badgeEl.textContent = TYPE_SHORT[device.type]
    const nameEl = document.createElement('span')
    nameEl.className = 'site-dev-name'
    nameEl.textContent = device.name
    const stateEl = document.createElement('span')
    stateEl.className = 'site-dev-state'
    stateEl.textContent = STATUS_LABELS[device.status]
    labelEl.append(badgeEl, nameEl, stateEl)
    labelEl.setAttribute('role', 'button')
    labelEl.tabIndex = 0
    labelEl.addEventListener('click', (event) => {
      event.stopPropagation()
      this.handleSelect(point.id, device.id)
    })
    labelEl.addEventListener('keydown', (event) => {
      if (event.key === 'Enter' || event.key === ' ') {
        event.preventDefault()
        event.stopPropagation()
        this.handleSelect(point.id, device.id)
      }
    })
    const labelObj = new CSS2DObject(labelEl)
    labelObj.position.set(Math.cos(angle) * 0.32, 0.86, Math.sin(angle) * 0.32)
    group.add(labelObj)

    pointGroup.add(group)

    const visual: DeviceVisual = {
      device,
      bodyMat,
      lensMat,
      groundRingMat,
      beamMat,
      spray,
      sprayCone,
      sprayHalo,
      sprayPositions,
      sprayPhases,
      sprayAngles,
      sprayRadials,
      spraySpins,
      labelEl,
      badgeEl,
      nameEl,
      stateEl,
      selected: false,
      spraying: false,
    }
    this.deviceVisuals.set(device.id, visual)
  }

  private refreshStates(): void {
    for (const visual of this.pointVisuals.values()) {
      this.applyPointState(visual)
    }
    for (const visual of this.deviceVisuals.values()) {
      this.applyDeviceState(visual)
    }
  }

  private applyPointState(visual: PointVisual): void {
    const point = this.points.get(visual.point.id) ?? visual.point
    visual.point = point
    const alarmCount = this.alarmCounts[point.id] ?? 0
    const hasAlarm = alarmCount > 0
    const selected = this.selectedPointId === point.id
    visual.alarmCount = alarmCount
    visual.selected = selected

    visual.alarmRingA.visible = hasAlarm
    visual.alarmRingB.visible = hasAlarm
    if (!hasAlarm) {
      visual.alarmRingA.scale.setScalar(1)
      visual.alarmRingB.scale.setScalar(1)
      visual.alarmRingA.material.opacity = 0.75
      visual.alarmRingB.material.opacity = 0.75
    }
    visual.selectedHalo.visible = selected

    visual.padMat.emissive.set(hasAlarm ? '#8b5712' : selected ? '#1d5b73' : '#10384c')
    visual.padMat.emissiveIntensity = hasAlarm ? 0.7 : selected ? 0.55 : 0.35
    visual.padRingMat.color.set(hasAlarm ? ALARM_COLOR : selected ? SELECT_COLOR : '#2dd4bf')
    visual.padRingMat.opacity = hasAlarm || selected ? 0.95 : 0.58

    visual.nameEl.textContent = point.name
    visual.alertEl.hidden = !hasAlarm
    visual.alertEl.textContent = hasAlarm ? `报警 ${alarmCount}` : ''
    visual.labelEl.className = [
      'site-label',
      'site-point-label',
      'is-actionable',
      hasAlarm ? 'has-alarm' : '',
      selected ? 'is-selected' : '',
    ]
      .filter(Boolean)
      .join(' ')
    visual.labelEl.setAttribute(
      'aria-label',
      `监测点 ${point.name}${hasAlarm ? `，${alarmCount} 条活动报警` : '，无活动报警'}`,
    )
  }

  private applyDeviceState(visual: DeviceVisual): void {
    const device = this.devices.get(visual.device.id) ?? visual.device
    visual.device = device
    const isDisabled = device.status === 'DISABLED'
    const color = STATUS_COLORS[device.status]
    const selected = this.selectedDeviceId === device.id
    const spraying =
      device.type === 'SPRINKLER' &&
      device.actuatorState === 'SPRAYING' &&
      device.status !== 'DISABLED'
    visual.selected = selected
    visual.spraying = spraying

    visual.bodyMat.color.set(color)
    visual.bodyMat.emissive.set(color)
    visual.bodyMat.emissiveIntensity = isDisabled
      ? 0.04
      : device.status === 'OFFLINE'
        ? 0.16
        : spraying
          ? 0.78
          : selected
            ? 0.68
            : 0.48

    if (visual.lensMat) {
      visual.lensMat.emissive.set(device.status === 'ONLINE' ? '#46c4ff' : '#24465e')
      visual.lensMat.emissiveIntensity = device.status === 'ONLINE' ? (selected ? 0.95 : 0.55) : 0.08
    }

    visual.groundRingMat.color.set(color)
    visual.groundRingMat.opacity = isDisabled ? 0.35 : selected ? 0.98 : 0.72
    visual.beamMat.color.set(color)
    visual.beamMat.opacity = isDisabled ? 0.1 : selected ? 0.5 : 0.28

    visual.spray.visible = spraying
    visual.sprayCone.visible = spraying
    visual.sprayHalo.visible = spraying

    const stateText = spraying ? '喷淋中' : STATUS_LABELS[device.status]
    visual.badgeEl.textContent = TYPE_SHORT[device.type]
    visual.nameEl.textContent = device.name
    visual.stateEl.textContent = stateText
    visual.labelEl.className = [
      'site-label',
      'site-device-label',
      'is-actionable',
      `type-${device.type.toLowerCase()}`,
      `is-${device.status.toLowerCase()}`,
      spraying ? 'is-spraying' : '',
      selected ? 'is-selected' : '',
    ]
      .filter(Boolean)
      .join(' ')
    visual.labelEl.setAttribute(
      'aria-label',
      `${TYPE_LABELS[device.type]} ${device.name}，${STATUS_LABELS[device.status]}${spraying ? '，喷淋中' : ''}`,
    )
  }

  /* ---------- Interaction ---------- */
  private handleSelect(pointId: string | null, deviceId: string | null): void {
    this.setSelection(pointId, deviceId)
    this.options.onSelect?.(this.selectedPointId, this.selectedDeviceId)
  }

  private raycastAt(clientX: number, clientY: number): THREE.Intersection[] {
    const rect = this.renderer.domElement.getBoundingClientRect()
    if (rect.width <= 0 || rect.height <= 0) return []
    this.pointer.set(
      ((clientX - rect.left) / rect.width) * 2 - 1,
      -((clientY - rect.top) / rect.height) * 2 + 1,
    )
    this.raycaster.setFromCamera(this.pointer, this.camera)
    return this.raycaster.intersectObjects(this.clickable, false)
  }

  private pickAt(clientX: number, clientY: number): void {
    const hits = this.raycastAt(clientX, clientY)
    const first = hits[0]?.object
    if (!first) {
      this.handleSelect(null, null)
      return
    }
    const pointId = typeof first.userData.pointId === 'string' ? first.userData.pointId : null
    const deviceId =
      typeof first.userData.deviceId === 'string' ? first.userData.deviceId : null
    this.handleSelect(pointId, deviceId)
  }

  private readonly handlePointerDown = (event: PointerEvent): void => {
    if (event.button !== 0) return
    this.pointerDown = { x: event.clientX, y: event.clientY }
    this.renderer.domElement.style.cursor = 'grabbing'
  }

  private readonly handlePointerUp = (event: PointerEvent): void => {
    const start = this.pointerDown
    this.pointerDown = null
    if (!start) return
    this.renderer.domElement.style.cursor = 'grab'
    const dx = event.clientX - start.x
    const dy = event.clientY - start.y
    if (dx * dx + dy * dy > 36) return
    this.pickAt(event.clientX, event.clientY)
  }

  private readonly handlePointerMove = (event: PointerEvent): void => {
    if (this.pointerDown) return
    const hit = this.raycastAt(event.clientX, event.clientY)[0]
    this.renderer.domElement.style.cursor = hit ? 'pointer' : 'grab'
  }

  private readonly handlePointerLeave = (): void => {
    if (!this.pointerDown) {
      this.renderer.domElement.style.cursor = 'grab'
    }
  }

  /* ---------- Animation ---------- */
  private readonly tick = (): void => {
    if (this.disposed) return
    this.raf = requestAnimationFrame(this.tick)
    const elapsed = (performance.now() - this.startTime) / 1000
    this.controls.update()
    this.animate(elapsed)
    this.renderer.render(this.scene, this.camera)
    this.labelRenderer.render(this.scene, this.camera)
  }

  private animate(elapsed: number): void {
    const t = this.reducedMotion ? 0 : elapsed

    for (const visual of this.pointVisuals.values()) {
      if (visual.alarmCount > 0) {
        const p1 = this.reducedMotion ? 0.22 : (t * 0.45) % 1
        visual.alarmRingA.scale.setScalar(1 + p1 * 0.55)
        visual.alarmRingA.material.opacity = (1 - p1) * 0.82
        const p2 = this.reducedMotion ? 0.62 : (t * 0.45 + 0.5) % 1
        visual.alarmRingB.scale.setScalar(1 + p2 * 0.55)
        visual.alarmRingB.material.opacity = (1 - p2) * 0.82
      }
      if (visual.selected) {
        const pulse = this.reducedMotion ? 0 : Math.sin(t * 2.6)
        visual.selectedHalo.scale.setScalar(1 + pulse * 0.035)
        visual.selectedHalo.material.opacity = 0.78 + pulse * 0.16
      }
    }

    for (const visual of this.deviceVisuals.values()) {
      if (!visual.spraying) continue

      const positions = visual.sprayPositions
      const count = positions.length / 3
      for (let i = 0; i < count; i += 1) {
        const phase = visual.sprayPhases[i] ?? 0
        const life = this.reducedMotion ? phase : (t * 0.9 + phase) % 1
        const angle = (visual.sprayAngles[i] ?? 0) + life * (visual.spraySpins[i] ?? 0)
        const radius = 0.06 + life * (visual.sprayRadials[i] ?? 0.5)
        const y = 2.7 * life - 2.9 * life * life
        positions[i * 3] = Math.cos(angle) * radius
        positions[i * 3 + 1] = y
        positions[i * 3 + 2] = Math.sin(angle) * radius
      }
      const attribute = visual.spray.geometry.getAttribute('position') as THREE.BufferAttribute
      attribute.needsUpdate = true

      const pulse = this.reducedMotion ? 0 : Math.sin(t * 4.5)
      visual.sprayCone.scale.set(0.96 + pulse * 0.04, 1, 0.96 + pulse * 0.04)
      visual.sprayCone.material.opacity = 0.1 + pulse * 0.03
      visual.sprayHalo.scale.setScalar(1 + pulse * 0.07)
      visual.sprayHalo.material.opacity = 0.55 + pulse * 0.2
    }
  }
}
